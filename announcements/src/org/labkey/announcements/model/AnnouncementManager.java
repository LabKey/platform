/*
 * Copyright (c) 2005-2026 Fred Hutchinson Cancer Research Center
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
package org.labkey.announcements.model;

import org.apache.commons.beanutils.BeanUtils;
import org.apache.commons.lang3.StringUtils;
import org.apache.logging.log4j.Logger;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;
import org.junit.Assert;
import org.junit.Test;
import org.labkey.announcements.AnnouncementsController;
import org.labkey.announcements.AnnouncementsController.ModeratorReviewAction;
import org.labkey.announcements.api.AnnouncementImpl;
import org.labkey.announcements.config.AnnouncementEmailConfig;
import org.labkey.api.announcements.CommSchema;
import org.labkey.api.announcements.EmailOption;
import org.labkey.api.announcements.api.AnnouncementService;
import org.labkey.api.announcements.api.DiscussionSrcTypeProvider;
import org.labkey.api.announcements.api.DiscussionSrcTypeProvider.Change;
import org.labkey.api.attachments.Attachment;
import org.labkey.api.attachments.AttachmentFile;
import org.labkey.api.attachments.AttachmentService;
import org.labkey.api.data.CompareType;
import org.labkey.api.data.Container;
import org.labkey.api.data.ContainerManager;
import org.labkey.api.data.CoreSchema;
import org.labkey.api.data.DbScope;
import org.labkey.api.data.PropertyManager;
import org.labkey.api.data.PropertyManager.WritablePropertyMap;
import org.labkey.api.data.SQLFragment;
import org.labkey.api.data.SimpleFilter;
import org.labkey.api.data.Sort;
import org.labkey.api.data.SqlExecutor;
import org.labkey.api.data.SqlSelector;
import org.labkey.api.data.Table;
import org.labkey.api.data.TableInfo;
import org.labkey.api.data.TableSelector;
import org.labkey.api.message.settings.MessageConfigService;
import org.labkey.api.message.settings.MessageConfigService.ConfigTypeProvider;
import org.labkey.api.message.settings.MessageConfigService.NotificationOption;
import org.labkey.api.query.FieldKey;
import org.labkey.api.query.RuntimeValidationException;
import org.labkey.api.search.SearchService;
import org.labkey.api.security.AuthenticationManager;
import org.labkey.api.security.SecurityManager;
import org.labkey.api.security.User;
import org.labkey.api.security.UserManager;
import org.labkey.api.security.permissions.AbstractContainerScopingTest;
import org.labkey.api.security.permissions.AdminPermission;
import org.labkey.api.security.permissions.ReadPermission;
import org.labkey.api.security.roles.ReaderRole;
import org.labkey.api.settings.LookAndFeelProperties;
import org.labkey.api.util.ContainerUtil;
import org.labkey.api.util.ExceptionUtil;
import org.labkey.api.util.GUID;
import org.labkey.api.util.HtmlString;
import org.labkey.api.util.HtmlStringBuilder;
import org.labkey.api.util.JunitUtil;
import org.labkey.api.util.MailHelper;
import org.labkey.api.util.MailHelper.BulkEmailer;
import org.labkey.api.util.MailHelper.MultipartMessage;
import org.labkey.api.util.PageFlowUtil;
import org.labkey.api.util.Pair;
import org.labkey.api.util.Path;
import org.labkey.api.util.TestContext;
import org.labkey.api.util.UnexpectedException;
import org.labkey.api.util.emailTemplate.EmailTemplateService;
import org.labkey.api.util.emailTemplate.UserOriginatedEmailTemplate;
import org.labkey.api.util.logging.LogHelper;
import org.labkey.api.view.ActionURL;
import org.labkey.api.view.HttpView;
import org.labkey.api.view.NavTree;
import org.labkey.api.view.NotFoundException;
import org.labkey.api.view.UnauthorizedException;
import org.labkey.api.view.ViewContext;
import org.labkey.api.webdav.SimpleDocumentResource;
import org.labkey.api.webdav.WebdavResource;
import org.labkey.api.wiki.WikiRendererType;
import org.labkey.api.wiki.WikiRenderingService;

import java.io.IOException;
import java.io.InputStream;
import java.lang.reflect.InvocationTargetException;
import java.sql.Timestamp;
import java.util.ArrayList;
import java.util.Calendar;
import java.util.Collection;
import java.util.Collections;
import java.util.Date;
import java.util.GregorianCalendar;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Predicate;
import java.util.stream.Collectors;

public class AnnouncementManager
{
    private static final Logger LOG = LogHelper.getLogger(AnnouncementManager.class, "Announcement handling");

    public static final SearchService.SearchCategory searchCategory = new SearchService.SearchCategory("message", "Messages");
    public static final WikiRendererType DEFAULT_MESSAGE_RENDERER_TYPE = WikiRendererType.MARKDOWN;

    private static final CommSchema _comm = CommSchema.getInstance();
    private static final CoreSchema _core = CoreSchema.getInstance();
    private static final EmailOption DEFAULT_EMAIL_OPTION = EmailOption.MESSAGES_MINE;

    private AnnouncementManager()
    {
    }

    private static @Nullable AnnouncementFullModel getAnnouncement(@Nullable Container c, @NotNull SimpleFilter filter)
    {
        if (c != null)
            filter.addCondition(FieldKey.fromParts("Container"), c);

        return new TableSelector(_comm.getTableInfoAnnouncements(), filter, null).getObject(AnnouncementFullModel.class);
    }

    public static @Nullable AnnouncementFullModel getAnnouncement(@Nullable Container c, long rowId)
    {
        return getAnnouncement(c, new SimpleFilter(FieldKey.fromParts("RowId"), rowId));
    }

    public static @Nullable AnnouncementFullModel getAnnouncement(@Nullable Container c, String entityId)
    {
        try
        {
            return getAnnouncement(c, new SimpleFilter(FieldKey.fromParts("EntityId"), new GUID(entityId)));
        }
        catch (IllegalArgumentException e)
        {
            // Bad GUID, no match!
            return null;
        }
    }

    // Get first rowlimit threads in this container, filtered using filter
    public static Pair<Collection<AnnouncementModel>, Boolean> getAnnouncements(Container c, SimpleFilter filter, Sort sort, int rowLimit)
    {
        filter.addCondition(FieldKey.fromParts("Container"), c);
        ArrayList<AnnouncementModel> recent = new TableSelector(_comm.getTableInfoThreads(), filter, sort).setMaxRows(rowLimit + 1).getArrayList(AnnouncementModel.class);

        Boolean limited = (recent.size() > rowLimit);

        if (limited)
            recent.remove(rowLimit); // Remove the last element to get back to size == rowLimit

        return new Pair<>(recent, limited);
    }


    // Get all threads in this container, filtered using filter
    public static @NotNull List<AnnouncementModel> getAnnouncements(Container c, SimpleFilter filter, Sort sort)
    {
        filter.addCondition(FieldKey.fromParts("Container"), c);

        return new TableSelector(_comm.getTableInfoThreads(), filter, sort).getArrayList(AnnouncementModel.class);
    }

    // Return a collection of announcementModels from a set of containers sorted by date created (newest first).
    public static @NotNull Collection<AnnouncementModel> getAnnouncements(Container... containers)
    {
        List<String> ids = new ArrayList<>();

        for (Container container : containers)
            ids.add(container.getId());

        SimpleFilter filter = new SimpleFilter(FieldKey.fromParts("Container"), ids, CompareType.IN);
        filter.addAllClauses(AnnouncementManager.IS_APPROVED_FILTER);
        Sort sort = new Sort("-Created");

        return new TableSelector(_comm.getTableInfoAnnouncements(), filter, sort).getCollection(AnnouncementModel.class);
    }

    public static @NotNull List<AnnouncementModel> getDiscussions(Container c, String identifier)
    {
        SimpleFilter filter = new SimpleFilter(FieldKey.fromParts("discussionSrcIdentifier"), identifier);
        return getAnnouncements(c, filter, new Sort("Created"));
    }

    public static Collection<AnnouncementModel> getResponses(AnnouncementModel parent)
    {
//        assert null == parent.getParent();  // TODO: Either assert or short circuit with empty collection

        SimpleFilter filter = new SimpleFilter(FieldKey.fromParts("container"), parent.getContainerId());
        filter.addCondition(FieldKey.fromParts("parent"), parent.getEntityId());
        filter.addAllClauses(AnnouncementManager.IS_APPROVED_FILTER);

        Sort sort = new Sort("Created");

        return new TableSelector(_comm.getTableInfoAnnouncements(), filter, sort).getCollection(AnnouncementModel.class);
    }


    private static ConfigTypeProvider _configProvider;

    public static ConfigTypeProvider getAnnouncementConfigProvider()
    {
        if (_configProvider == null)
        {
            _configProvider = MessageConfigService.get().getConfigType(AnnouncementEmailConfig.TYPE);
            assert(_configProvider != null);
        }
        return _configProvider;
    }

    public static void saveEmailPreference(User user, Container c, int emailPreference, String srcIdentifier)
    {
        saveEmailPreference(user, c, user, emailPreference, srcIdentifier);
    }

    public static synchronized void saveEmailPreference(User currentUser, Container c, User projectUser, int emailPreference, String srcIdentifier)
    {
        getAnnouncementConfigProvider().savePreference(currentUser, c, projectUser, emailPreference, srcIdentifier);
    }

    public static AnnouncementModel getLatestPost(Container c, AnnouncementModel parent) throws NotFoundException
    {
        Integer postId = getLatestPostId(parent);

        if (null == postId)
            throw new NotFoundException("Can't find most recent post");

        return getAnnouncement(c, postId);
    }

    public static @Nullable Integer getLatestPostId(AnnouncementModel parent)
    {
        SQLFragment sql = SQLFragment.unsafe("SELECT LatestId FROM ");
        sql.append(_comm.getTableInfoThreads(), "t");
        sql.unsafeAppend(" WHERE RowId = ?", parent.getRowId());
        return new SqlSelector(_comm.getSchema(), sql).getObject(Integer.class);
    }

    public static AnnouncementModel insertAnnouncement(Container c, User user, AnnouncementModel insert, List<AttachmentFile> files) throws IOException, RuntimeValidationException
    {
        return insertAnnouncement(c, user, insert, files, true);
    }

    public static AnnouncementModel insertAnnouncement(Container c, User user, AnnouncementModel insert, List<AttachmentFile> files, boolean sendEmailNotifications) throws IOException, RuntimeValidationException
    {
        DiscussionSrcTypeProvider typeProvider = AnnouncementService.get().getDiscussionSrcTypeProvider(insert.getDiscussionSrcEntityType());
        if (null != typeProvider)
            typeProvider.validateInsert(c, insert.getDiscussionSrcIdentifier());

        insert = validateModelWithSideEffects(insert, c, user, true);

        // If no srcIdentifier is set and this is a parent message, set its source to the container
        if (insert.getDiscussionSrcIdentifier() == null && insert.getParent() == null)
        {
            insert.setDiscussionSrcIdentifier(c.getEntityId().toString());
        }
        insert.beforeInsert(user, c.getId());
        AnnouncementModel ann = Table.insert(user, _comm.getTableInfoAnnouncements(), insert);

        try
        {
            List<Integer> userIds = ann.getMemberListIds();

            // Attach member list to current message/response. This gives us a history of changes and is needed to handle moderator reviews.
            saveMemberList(user, userIds, ann.getRowId());
        }
        catch (Exception e)
        {
            ExceptionUtil.logExceptionToMothership(null, e);
        }

        try
        {
            AttachmentService.get().addAttachments(ann.getAttachmentParent(), files, user);
        }
        finally
        {
            // If addAttachment() throws, still call approve() or notifyModerators, as appropriate. #30178

            ModeratorReview mr = ModeratorReview.get(getMessageBoardSettings(c).getModeratorReview());

            if (mr.isApproved(c, user, insert.getParent() == null))
                approve(c, user, sendEmailNotifications, ann, ann.getCreated());
            else
                notifyModerators(c, user, ann);

            // Wait until new announcement is approved, otherwise it won't be visible to callers
            notifyDiscussionProviderOfChange(c, user, ann, Change.Insert);
        }

        // The approval state, attachments, etc. may have changed after insert.
        // Return an up-to-date copy of the model.
        return getAnnouncement(c, ann.getRowId());
    }

    private static void notifyDiscussionProviderOfChange(Container c, @Nullable User user, AnnouncementModel ann, Change change)
    {
        DiscussionSrcTypeProvider typeProvider = AnnouncementService.get().getDiscussionSrcTypeProvider(ann.getDiscussionSrcEntityType());
        if (null != typeProvider)
        {
            try
            {
                if (null == user)
                {
                    ViewContext ctx = HttpView.currentContext();

                    if (null != ctx)
                        user = ctx.getUser();

                    if (null == user)
                    {
                        LOG.warn("Could not determine current user; skipping discussion change notification.");
                        return;
                    }
                }

                typeProvider.discussionChanged(c, user, ann.getDiscussionSrcIdentifier(), change, new AnnouncementImpl(ann));
            }
            catch (Throwable e)
            {
                // Don't allow providers to fail the current operation
                ExceptionUtil.logExceptionToMothership(null, e);
            }
        }
    }

    public static void approve(Container c, User user, boolean sendEmailNotifications, AnnouncementModel ann, Date date)
    {
        // This checks for multiple moderator race condition, #34266
        if (updateApproved(c, ann, date))
        {
            // Send email if there's body text or an attachment.
            if (sendEmailNotifications && SHOULD_SEND_ANNOUNCEMENT_NOTIFICATION.test(ann) && (null != ann.getBody() || !ann.getAttachments().isEmpty()))
            {
                String rendererTypeName = ann.getRendererType();
                WikiRendererType currentRendererType = (null == rendererTypeName ? null : WikiRendererType.valueOf(rendererTypeName));
                if (null == currentRendererType)
                {
                    currentRendererType = DEFAULT_MESSAGE_RENDERER_TYPE;
                }
                sendNotificationEmails(ann, currentRendererType, c, user);
            }

            indexThread(ann, c);
        }
    }

    // Send notifications if announcement has no associated DiscussionSrcTypeProvider or shouldSendEmailNotifications() is true
    static final Predicate<AnnouncementModel> SHOULD_SEND_ANNOUNCEMENT_NOTIFICATION = new Predicate<>()
    {
        private static final AnnouncementService SVC = AnnouncementService.get();

        @Override
        public boolean test(AnnouncementModel ann)
        {
            DiscussionSrcTypeProvider provider = SVC.getDiscussionSrcTypeProvider(ann.getDiscussionSrcEntityType());
            return null == provider || provider.shouldSendEmailNotifications();
        }
    };

    private static void notifyModerators(Container c, User user, AnnouncementModel ann)
    {
        String name = AnnouncementManager.getMessageBoardSettings(c).getConversationName();
        BulkEmailer emailer = new BulkEmailer(user);

        // Only admins should be part of the moderator review process, but we will still respect their email subscription
        // preferences for this container
        IndividualEmailPrefsSelector sel = new IndividualEmailPrefsSelector(c);
        Set<User> subscribers = sel.getNotificationUsers(ann);

        List<User> admins = new ArrayList<>(SecurityManager.getUsersWithPermissions(c, Collections.singleton(AdminPermission.class)));
        admins.retainAll(subscribers);

        List<String> toList = admins.stream()
            .map(User::getEmail)
            .collect(Collectors.toList());

        if (toList.isEmpty())
        {
            LOG.warn("New {} requires moderator review, but no moderators are subscribed to receive 'Individual' notifications in this folder: {}", name.toLowerCase(), c.getPath());
        }
        else
        {
            MultipartMessage msg = MailHelper.createMultipartMessage();

            try
            {
                msg.setFrom(LookAndFeelProperties.getInstance(c).getSystemEmailAddress());
                msg.setSubject("New " + name.toLowerCase() + " in " + c.getPath() + " (" + c.getTitle() + ") requires moderator review");

                String content = "Please visit the Moderator Review page at " + new ActionURL(ModeratorReviewAction.class, c).getURIString() +
                        "\n\nSubject: " + ann.getTitle() +
                        "\nUser: " + user.getDisplayName(user) + " (" + user.getEmail() + ")" +
                        "\n" + name + ": " + AnnouncementsController.getThreadURL(c, ann.getEntityId(), ann.getRowId()).getURIString();

                msg.setTextContent(content);
                emailer.addMessage(toList, msg);
                emailer.start();
            }
            catch (Exception e)
            {
                ExceptionUtil.logExceptionToMothership(null, e);
            }
        }
    }

    public static Permissions getPermissions(Container c, User user, Settings settings)
    {
        if (settings.isSecureOn())
            return new SecureMessageBoardPermissions(c, user, settings);
        else
            return new NormalMessageBoardPermissions(c, user, settings);
    }

    private static AnnouncementModel validateModelWithSideEffects(AnnouncementModel model, Container c, User user, boolean isInsert) throws RuntimeValidationException
    {
        Settings settings = getMessageBoardSettings(c);

        // Validate title
        if (StringUtils.trimToNull(model.getTitle()) == null)
            throw new RuntimeValidationException("Title must not be blank.");

        // Validate member list
        String memberListInput = model.getMemberListInput();
        List<Integer> memberListIds = new ArrayList<>();

        boolean currentUserCanSeeEmails = SecurityManager.canSeeUserDetails(c, user);
        if (!StringUtils.isEmpty(memberListInput))
        {
            List<String> parsedMemberList = UserManager.parseUserListInput(StringUtils.split(StringUtils.trimToEmpty(memberListInput), "\n"));

            for (String userEntry : parsedMemberList)
            {
                try
                {
                    memberListIds.add(Integer.parseInt(userEntry));
                }
                catch (NumberFormatException nfe)
                {
                    throw new RuntimeValidationException(userEntry + ": Invalid email address or user");
                }
            }

            // New up an announcementModel to check permissions for the member list
            AnnouncementModel ann = new AnnouncementModel();
            ann.setMemberListIds(memberListIds);

            for (Integer userId : memberListIds)
            {
                User memberUser = UserManager.getUser(userId);

                if (null == memberUser)
                    throw new RuntimeValidationException(userId + ": Invalid id for user");

                Permissions perm = getPermissions(c, memberUser, settings);

                if (!perm.allowRead(ann))
                    throw new RuntimeValidationException("Can't add " + (currentUserCanSeeEmails ? memberUser.getEmail() : memberUser.getDisplayName(user)) + " to the member list: This user doesn't have permission to read the thread.");
            }
        }

        // side-effect
        model.setMemberListIds(memberListIds);

        // Default assignedTo upon insert
        if (isInsert && model.getAssignedTo() == null && settings.getDefaultAssignedTo() != null)
        {
            // side-effect
            model.setAssignedTo(settings.getDefaultAssignedTo());
        }

        // Validate assignedTo
        Integer assignedTo = model.getAssignedTo();

        if (null != assignedTo)
        {
            User assignedToUser = UserManager.getUser(assignedTo);

            if (null == assignedToUser)
                throw new RuntimeValidationException("Assigned to user " + assignedTo + ": Doesn't exist");

            Permissions perm = getPermissions(c, assignedToUser, settings);

            // New up an announcementModel to check permissions for the assigned to user
            AnnouncementModel ann = new AnnouncementModel();
            ann.setMemberListIds(memberListIds);

            if (!perm.allowRead(ann))
                throw new RuntimeValidationException("Can't assign to " + (currentUserCanSeeEmails ? assignedToUser.getEmail() : assignedToUser.getDisplayName(user)) + ": This user doesn't have permission to read the thread.");
        }

        // Validate and sanitize HTML body
        if ("HTML".equals(model.getRendererType()))
        {
            String body = model.getBody();

            if (!StringUtils.isEmpty(body))
            {
                boolean hasDeveloperPermission = user.isTrustedBrowserDev();
                Collection<String> validateErrors = new LinkedList<>();

                body = PageFlowUtil.validateHtml(body, validateErrors, hasDeveloperPermission);

                if (!validateErrors.isEmpty())
                    throw new RuntimeValidationException("Invalid HTML markup. " + String.join("\n", validateErrors));

                // side-effect
                if (hasDeveloperPermission)
                    model.setBody(body);
                else
                    model.setBody(PageFlowUtil.sanitizeHtml(body, validateErrors));
            }
        }

        return model;
    }

    // Magic date value used to mark an announcement that a moderator has reviewed and marked as spam
    static final Date SPAM_MAGIC_DATE = new Date(0);

    // Standard filters for retrieving specific classes of messages (approved, spam, needs review)
    public static final SimpleFilter IS_APPROVED_FILTER = new SimpleFilter(FieldKey.fromParts("Approved"), AnnouncementManager.SPAM_MAGIC_DATE, CompareType.GT);
    public static final SimpleFilter IS_SPAM_FILTER = new SimpleFilter(FieldKey.fromParts("Approved"), AnnouncementManager.SPAM_MAGIC_DATE, CompareType.EQUAL);
    public static final SimpleFilter REQUIRES_REVIEW_FILTER = new SimpleFilter(FieldKey.fromParts("Approved"), null, CompareType.ISBLANK);

    public static void markAsSpam(Container c, AnnouncementModel ann)
    {
        updateApproved(c, ann, SPAM_MAGIC_DATE);
    }

    // Execute direct SQL (not Table.update())... I don't think we want to change Modified or ModifiedBy. Could consider adding column for Moderator, though.
    // Returns true if an update was made, false if not (e.g., message was already reviewed).
    private static boolean updateApproved(Container c, AnnouncementModel ann, Date date)
    {
        TableInfo ti = CommSchema.getInstance().getTableInfoAnnouncements();
        return new SqlExecutor(ti.getSchema()).execute(SQLFragment.unsafe("UPDATE ").append(ti).unsafeAppend(" SET Approved = ? WHERE Container = ? AND RowId = ? AND Approved IS NULL", date, c, ann.getRowId())) > 0;
    }

    // Render and send all the email notifications on a background thread, #13143
    private static void sendNotificationEmails(final AnnouncementModel a, final WikiRendererType currentRendererType, final Container c, final User user)
    {
        Thread renderAndEmailThread = new Thread(() -> {
            Settings settings = getMessageBoardSettings(c);

            boolean isResponse = null != a.getParent();
            AnnouncementModel parent = a;
            if (isResponse)
                parent = getAnnouncement(c, a.getParent());

            //  See bug #6585 -- thread might have been deleted already
            if (null == parent)
                return;

            // Send a notification email to everyone on the member list.
            IndividualEmailPrefsSelector sel = new IndividualEmailPrefsSelector(c);
            Set<User> recipients = sel.getNotificationUsers(a);
            if (!recipients.isEmpty())
            {
                BulkEmailer emailer = new BulkEmailer(user);

                String messageId = "<" + a.getEntityId() + "@" + AuthenticationManager.getDefaultDomain() + ">";
                String references = messageId + " <" + parent.getEntityId() + "@" + AuthenticationManager.getDefaultDomain() + ">";

                List<Integer> memberList = a.getMemberListIds();

                for (User recipient : recipients)
                {
                    // Make sure the user hasn't lost their permission to read in this container since they were
                    // subscribed
                    if (c.hasPermission(recipient, ReadPermission.class))
                    {
                        Permissions perm = AnnouncementsController.getPermissions(c, recipient, settings);
                        ActionURL changePreferenceURL;
                        EmailNotificationBean.Reason reason;

                        if (memberList.contains(recipient.getUserId()))
                        {
                            reason = EmailNotificationBean.Reason.memberList;
                            changePreferenceURL = new ActionURL(AnnouncementsController.RemoveFromMemberListAction.class, c);
                            changePreferenceURL.addParameter("userId", String.valueOf(recipient.getUserId()));
                            changePreferenceURL.addParameter("messageId", String.valueOf(a.getRowId())); // Most recent member list is always attached to the most recent response
                        }
                        else
                        {
                            reason = EmailNotificationBean.Reason.signedUp;
                            changePreferenceURL = AnnouncementsController.getEmailPreferencesURL(c, AnnouncementsController.getBeginURL(c), a.lookupSrcIdentifier());
                        }

                        try
                        {
                            MultipartMessage m = getMessage(c, recipient, settings, perm, parent, a, isResponse, changePreferenceURL, currentRendererType, reason, user);
                            m.setHeader("References", references);
                            m.setHeader("Message-ID", messageId);

                            emailer.addMessage(recipient.getEmail(), m);
                        }
                        catch (Exception e)
                        {
                            ExceptionUtil.logExceptionToMothership(null, e);
                        }
                    }
                }

                //noinspection CallToThreadRun
                emailer.run();  // We're already in a background thread... no need to start another one
            }
        });

        renderAndEmailThread.start();
    }

    private static MultipartMessage getMessage(Container c, User recipient, Settings settings, @NotNull Permissions perm, AnnouncementModel parent, AnnouncementModel a, boolean isResponse, ActionURL removeURL, WikiRendererType currentRendererType, EmailNotificationBean.Reason reason, User sender) throws Exception
    {
        ActionURL threadURL = AnnouncementsController.getThreadURL(c, parent.getEntityId(), a.getRowId());

        try (ViewContext.StackResetter ignore = ViewContext.pushMockViewContext(recipient, c, threadURL))
        {
            EmailNotificationBean notificationBean = new EmailNotificationBean(c, recipient, settings, perm, parent, a, isResponse, removeURL, currentRendererType, reason);

            NotificationEmailTemplate template = EmailTemplateService.get().getEmailTemplate(NotificationEmailTemplate.class, c);
            template.init(notificationBean, sender);
            MultipartMessage message = MailHelper.createMultipartMessage();
            template.renderAllToMessage(message, c);
            message.addHeader("List-Unsubscribe", template.emailPreferencesURL);

            return message;
        }
    }

    private static synchronized void saveMemberList(User user, List<Integer> userIds, int messageId)
    {
        // TODO: Should delete/insert only on diff
        if (null != userIds)
        {
            Table.delete(_comm.getTableInfoMemberList(), new SimpleFilter(FieldKey.fromParts("MessageId"), messageId));

            for (Integer userId : userIds)
                Table.insert(user, _comm.getTableInfoMemberList(), PageFlowUtil.map("MessageId", messageId, "UserId", userId));
        }
    }


    // Most recent member list is attached to the most recent approved post
    static List<Integer> getMemberList(AnnouncementModel ann)
    {
        Integer latestPostId = getLatestPostId(ann);
        return getPostMemberList(latestPostId != null ? latestPostId : ann.getRowId());
    }

    // The member list saved on this specific post, which is the thread's current list only if it's the latest post
    public static List<Integer> getPostMemberList(int messageId)
    {
        SQLFragment sql = SQLFragment.unsafe("SELECT UserId FROM ").append(_comm.getTableInfoMemberList()).unsafeAppend(" WHERE MessageId = ?", messageId);

        return new SqlSelector(_comm.getSchema(), sql).getArrayList(Integer.class);
    }


    // GH Issue 1688, GH Issue 1853: callers check permissions on rowId in c, so the update must not name another row or folder
    public static AnnouncementModel updateAnnouncement(@NotNull Container c, User user, int rowId, AnnouncementModel update, List<AttachmentFile> files) throws IOException, RuntimeValidationException
    {
        // Query updates can echo back Container: null, which names no folder rather than another one
        if (StringUtils.isBlank(update.getContainerId()))
            update.setContainerId(c.getId());
        if (!c.getId().equalsIgnoreCase(update.getContainerId()) || update.getRowId() != rowId)
            throw new UnauthorizedException();
        AnnouncementModel current = getAnnouncement(c, rowId);
        if (current == null)
            throw new NotFoundException("No announcement with id " + rowId);
        update = validateModelWithSideEffects(update, c, user, false);

        update.beforeUpdate(user, current); // This preserves Created, CreatedBy, EntityId, etc.
        // An edit must not move the post to another thread or discussion source
        update.setParent(current.getParent());
        update.setDiscussionSrcIdentifier(current.getDiscussionSrcIdentifier());
        update.setDiscussionSrcEntityType(current.getDiscussionSrcEntityType());
        AnnouncementModel result = Table.update(user, _comm.getTableInfoAnnouncements(), update, update.getRowId());
        notifyDiscussionProviderOfChange(c, user, result, Change.Update);

        // Member list is attached to each post/response
        saveMemberList(user, result.getMemberListIds(), result.getRowId());

        try
        {
            AttachmentService.get().addAttachments(update.getAttachmentParent(), files, user);
        }
        finally
        {
            indexThread(update, c);
        }

        return result;
    }

    public static Map<String, Integer> updateContainer(List<String> discussionSrcIds, Container targetContainer, User user)
    {
        // move the attachments associated with the comments
        SimpleFilter filter = new SimpleFilter(FieldKey.fromParts("discussionSrcIdentifier"), discussionSrcIds, CompareType.IN);
        TableSelector selector = new TableSelector(_comm.getTableInfoAnnouncements(), Collections.singleton("entityId"), filter, null);
        Map<String, Integer> updateCounts = new HashMap<>();
        updateCounts.put("attachments", Table.updateContainer(_core.getTableInfoAttachmentPointers(), "parent", selector.getArrayList(String.class), targetContainer, user, false));
        updateCounts.put("announcements", Table.updateContainer(_comm.getTableInfoAnnouncements(), "discussionSrcIdentifier", discussionSrcIds, targetContainer, user, false));
        return updateCounts;
    }


    private static void deleteAnnouncement(AnnouncementModel ann)
    {
        // Delete the member list associated with this announcement
        Table.delete(_comm.getTableInfoMemberList(), new SimpleFilter(FieldKey.fromParts("MessageId"), ann.getRowId()));
        // Delete the announcement
        Table.delete(_comm.getTableInfoAnnouncements(), ann.getRowId());
        // Too hard to thread User through all the callers. notifyDiscussionProviderOfChange() will attempt to pull user from current context.
        notifyDiscussionProviderOfChange(ContainerManager.getForId(ann.getContainerId()), null, ann, Change.Delete);
        // Delete attachments to the announcement
        AttachmentService.get().deleteAttachments(ann.getAttachmentParent());
    }


    public static void deleteAnnouncement(Container c, long rowId)
    {
        AnnouncementModel ann;

        try (DbScope.Transaction transaction = _comm.getSchema().getScope().ensureTransaction())
        {
            ann = getAnnouncement(c, rowId);
            if (ann != null)
            {
                deleteAnnouncement(ann);

                ann.getResponses().forEach(AnnouncementManager::deleteAnnouncement);
            }

            transaction.commit();
        }

        if (ann != null)
        {
            unindexThread(ann);
        }
    }


    public static void deleteUserFromAllMemberLists(User user)
    {
        Table.delete(_comm.getTableInfoMemberList(), new SimpleFilter(FieldKey.fromParts("UserId"), user.getUserId()));
    }

    // Deletes user from a single announcement (we should be passing in the most recent response). If the most recent response is then
    // deleted, the user will be back on the member list.
    public static void deleteUserFromMemberList(User user, int messageId)
    {
        Table.delete(_comm.getTableInfoMemberList(), new SimpleFilter(FieldKey.fromParts("UserId"), user.getUserId()).addCondition(FieldKey.fromParts("MessageId"), messageId));
    }

    public static int getUserEmailOption(Container c, User user, String srcIdentifier)
    {
        MessageConfigService.UserPreference emailPref = getAnnouncementConfigProvider().getPreference(c, user, srcIdentifier);

        //user has not yet defined email preference; return project default
        if (emailPref == null)
            return EmailOption.NOT_SET.getValue();
        else
            return emailPref.getEmailOptionId();
    }

    public static long getMessageCount(Container c)
    {
        return new TableSelector(_comm.getTableInfoAnnouncements(), SimpleFilter.createContainerFilter(c), null).getRowCount();
    }

    public static Collection<? extends NotificationOption> getEmailOptions()
    {
        return getAnnouncementConfigProvider().getOptions();
    }

    public static void saveDefaultEmailOption(Container c, int emailOption)
    {
        WritablePropertyMap props = PropertyManager.getWritableProperties(c, "defaultEmailSettings", true);
        props.put("defaultEmailOption", Integer.toString(emailOption));
        props.save();
    }

    public static int getDefaultEmailOption(Container c)
    {
        Map<String, String> props = PropertyManager.getProperties(c, "defaultEmailSettings");

        if (props.isEmpty())
        {
            return DEFAULT_EMAIL_OPTION.getValue();
        }
        else
        {
            String option = props.get("defaultEmailOption");

            if (option != null)
                return validate(Integer.parseInt(option));
            else
                throw new IllegalStateException("Invalid stored property value.");
        }
    }

    private static int validate(int option)
    {
        if (EmailOption.isValid(option))
            return option;
        else
            return EmailOption.MESSAGES_NONE.getValue();
    }

    public static final String MESSAGE_BOARD_SETTINGS = "messageBoardSettings";

    public static void saveMessageBoardSettings(Container c, Settings settings)
    {
        WritablePropertyMap props = PropertyManager.getWritableProperties(c, MESSAGE_BOARD_SETTINGS, true);
        props.clear();  // Get rid of old props (e.g., userList, see #13882)
        props.put("boardName", settings.getBoardName());
        props.put("conversationName", settings.getConversationName());
        props.put("secure", settings.getSecure());
        props.put("status", String.valueOf(settings.hasStatus()));
        props.put("expires", String.valueOf(settings.hasExpires()));
        props.put("assignedTo", String.valueOf(settings.hasAssignedTo()));
        props.put("formatPicker", String.valueOf(settings.hasFormatPicker()));
        props.put("memberList", String.valueOf(settings.hasMemberList()));
        props.put("sortOrderIndex", String.valueOf(settings.getSortOrderIndex()));
        props.put("defaultAssignedTo", null == settings.getDefaultAssignedTo() ? null : settings.getDefaultAssignedTo().toString());
        props.put("titleEditable", String.valueOf(settings.isTitleEditable()));
        props.put("includeGroups", String.valueOf(settings.includeGroups()));
        props.put("moderatorReview", settings.getModeratorReview());
        props.save();
    }

    public static Settings getMessageBoardSettings(Container c)
    {
        Map<String, String> props = PropertyManager.getProperties(c, MESSAGE_BOARD_SETTINGS);
        Settings settings = new Settings();
        settings.setDefaults();
        try
        {
            BeanUtils.populate(settings, props);
        }
        catch (IllegalAccessException | InvocationTargetException e)
        {
            throw new RuntimeException(e);
        }
        return settings;
    }


    public static void purgeContainer(Container c)
    {
        // Note: Attachments are handled by AttachmentServiceImpl

        // Delete rows from UserList first because of the FK
        SQLFragment sql = SQLFragment.unsafe("DELETE FROM ")
            .append(CommSchema.getInstance().getTableInfoMemberList())
            .unsafeAppend(" WHERE MessageId IN (SELECT RowId FROM ")
            .append(CommSchema.getInstance().getTableInfoAnnouncements())
            .unsafeAppend(" WHERE Container = ?)", c);
        new SqlExecutor(CommSchema.getInstance().getSchema()).execute(sql);

        // Now delete the announcements
        ContainerUtil.purgeTable(_comm.getTableInfoAnnouncements(), c, null);
    }

    public static void indexMessages(SearchService.TaskIndexingQueue queue, Date modifiedSince)
    {
        indexMessages(queue, modifiedSince, null);
    }


    public static void indexMessages(SearchService.TaskIndexingQueue queue, Date modifiedSince, @Nullable String threadId)
    {
        if ((null != modifiedSince && null != threadId))
            throw new IllegalArgumentException();
        // make sure the container still exists
        Container c = queue.getContainer();
        if (null == c || isSecure(c))
            return;

        SQLFragment sql = SQLFragment.unsafe("SELECT EntityId FROM ").append(_comm.getTableInfoThreads()).unsafeAppend(" _t_ ");
        sql.unsafeAppend(" WHERE Container = ?", c);

        if (null != threadId)
        {
            sql.unsafeAppend(" AND EntityId = ?", threadId);
        }
        else
        {
            SQLFragment modified = new SearchService.LastIndexedClause(_comm.getTableInfoThreads(), modifiedSince, "_t_").toSQLFragment(null, null);
            if (!modified.isEmpty())
                sql.unsafeAppend(" AND ").append(modified);
        }

        // Push a ViewContext onto the stack before translating the bodies; announcements may need this to render embedded webparts.
        try (ViewContext.StackResetter ignored = ViewContext.pushMockViewContext(User.getSearchUser(), c, new ActionURL()))
        {
            new SqlSelector(_comm.getSchema(), sql).forEach(rs ->
            {
                String entityId = rs.getString(1);
                AnnouncementModel ann = AnnouncementManager.getAnnouncement(c, entityId);

                if (null != ann)
                {
                    String docid = "thread:" + entityId;
                    ActionURL url = new ActionURL(AnnouncementsController.ThreadAction.class, null);
                    url.setExtraPath(c.getId());
                    url.addParameter("entityId", entityId);

                    Map<String, Object> props = new HashMap<>();
                    props.put(SearchService.PROPERTY.categories.toString(), searchCategory.toString());
                    props.put(SearchService.PROPERTY.title.toString(), ann.getTitle());  // Title is fine for both indexing and displaying

                    StringBuilder html = new StringBuilder(ann.translateBody().toString());

                    for (AnnouncementModel response : ann.getResponses())
                        html.append(" ").append(response.translateBody());

                    SimpleDocumentResource sdr = new SimpleDocumentResource(
                            new Path(docid),
                            docid,
                            c.getEntityId(),
                            "text/html",
                            html.toString(),
                            url,
                            UserManager.getUser(ann.getCreatedBy()), ann.getCreated(),
                            UserManager.getUser(ann.getModifiedBy()), ann.getModified(),
                            props)
                    {
                        @Override
                        public void setLastIndexed(long ms, long modified)
                        {
                            AnnouncementManager.setLastIndexed(entityId, ms);
                        }
                    };

                    queue.addResource(sdr);
                }
            });
        }

        // Get the attachments... unfortunately, they're attached to individual announcementModels, not to the thread,
        // so we need a different query.
        // find all messages that have attachments
        sql = SQLFragment.unsafe("SELECT a.EntityId, MIN(CAST(a.Parent AS VARCHAR(36))) as parent, MIN(a.Title) AS title FROM ").append(_comm.getTableInfoAnnouncements()).unsafeAppend(" a INNER JOIN ").append(CoreSchema.getInstance().getTableInfoAttachmentPointers(), "d").unsafeAppend(" ON a.entityid = d.parent");
        sql.unsafeAppend("\nWHERE a.container = ?", c);
        if (null != threadId)
        {
            sql.unsafeAppend(" AND (a.entityId = ? OR a.parent = ?)", threadId, threadId);
        }
        else
        {
            SQLFragment modified = new SearchService.LastIndexedClause(CoreSchema.getInstance().getTableInfoAttachmentPointers(), modifiedSince, "d").toSQLFragment(null, null);
            if (!modified.isEmpty())
                sql.unsafeAppend(" AND ").append(modified);
        }
        sql.unsafeAppend("\nGROUP BY a.EntityId");

        final Collection<String> annIds = new HashSet<>();
        final Map<String, AnnouncementModel> map = new HashMap<>();

        new SqlSelector(_comm.getSchema(), sql).forEach(rs ->
        {
            String entityId = rs.getString(1);
            String parent = rs.getString(2);
            String title = rs.getString(3);

            annIds.add(entityId);
            AnnouncementModel ann = new AnnouncementModel();
            ann.setEntityId(entityId);
            ann.setParent(parent);
            ann.setContainer(c.getId());
            ann.setTitle(title);
            map.put(entityId, ann);
        });

        if (!annIds.isEmpty())
        {
            List<Pair<String, String>> list = AttachmentService.get().listAttachmentsForIndexing(annIds, modifiedSince);
            ActionURL urlThread = new ActionURL(AnnouncementsController.ThreadAction.class, null);
            urlThread.setExtraPath(c.getId());

            for (Pair<String, String> pair : list)
            {
                String entityId = pair.first;
                String documentName = pair.second;
                AnnouncementModel ann = map.get(entityId);
                ActionURL attachmentUrl = AnnouncementsController.getDownloadURL(ann, documentName);
                attachmentUrl.setExtraPath(ann.getContainerId());

                String e = StringUtils.isEmpty(ann.getParent()) ? ann.getEntityId() : ann.getParent();
                NavTree t = new NavTree("message", urlThread.clone().addParameter("entityId", e));
                String nav = NavTree.toJS(Collections.singleton(t), null, false, true).toString();

                String displayTitle = "\"" + documentName + "\" attached to message \"" + ann.getTitle() + "\"";
                WebdavResource attachmentRes = AttachmentService.get().getDocumentResource(
                        new Path(entityId, documentName),
                        attachmentUrl, displayTitle,
                        ann.getAttachmentParent(),
                        documentName, searchCategory);
                attachmentRes.getMutableProperties().put(SearchService.PROPERTY.navtrail.toString(), nav);
                queue.addResource(attachmentRes);
            }
        }
    }


    private static boolean isSecure(@NotNull Container c)
    {
        return AnnouncementManager.getMessageBoardSettings(c).isSecureOn();
    }


    public static void setLastIndexed(String entityId, long ms)
    {
        new SqlExecutor(_comm.getSchema()).execute(
                SQLFragment.unsafe("UPDATE comm.Announcements SET LastIndexed=? WHERE EntityId=?",
                new Timestamp(ms), entityId));
    }


    private static void unindexThread(@NotNull AnnouncementModel ann)
    {
        String docid = "thread:" + ann.getEntityId();
        SearchService.get().deleteResource(docid);
        // Note: Attachments are unindexed by attachment service
    }


    static void indexThread(AnnouncementModel ann, Container c)
    {
        String parent = null == ann.getParent() ? ann.getEntityId() : ann.getParent();
        // indexMessages is overkill, but I don't want to duplicate the code
        indexMessages(SearchService.get().defaultTask().getQueue(c, SearchService.PRIORITY.modified), null, parent);
    }

    public static HtmlString getUserDetailsLink(Container container, User currentUser, int formattedUserId, boolean includeGroups, boolean forEmail)
    {
        HtmlStringBuilder builder = HtmlStringBuilder.of();

        // Email link shows display name and not html link
        if (forEmail)
        {
            builder.append(UserManager.getDisplayName(formattedUserId, currentUser));
        }
        else
        {
            builder.append(UserManager.getUserDetailsHTMLLink(container, currentUser, formattedUserId));
        }

        if (includeGroups)
        {
            HtmlString groupList = SecurityManager.getGroupList(container, UserManager.getUser(formattedUserId));
            if (!groupList.isEmpty())
            {
                builder.append(" (").append(groupList).append(")");
            }
        }

        return builder.getHtmlString();
    }


    public static class TestCase extends Assert
    {
        private void purgeAnnouncements(Container c, boolean verifyEmpty)
        {
            SQLFragment deleteDocuments = SQLFragment.unsafe("DELETE FROM ").append(_core.getTableInfoAttachmentPointers()).unsafeAppend(" WHERE Container = ? AND Parent IN (SELECT EntityId FROM ", c).append(_comm.getTableInfoAnnouncements()).unsafeAppend(" WHERE Container = ?)", c);
            int docs = new SqlExecutor(_comm.getSchema()).execute(deleteDocuments);
            SQLFragment deleteAnnouncements = SQLFragment.unsafe("DELETE FROM ").append(_comm.getTableInfoAnnouncements()).unsafeAppend(" WHERE Container = ?", c);
            int pages = new SqlExecutor(_comm.getSchema()).execute(deleteAnnouncements);

            if (verifyEmpty)
            {
                assertEquals(0, docs);
                assertEquals(0, pages);
            }
        }


        @Test
        public void testAnnouncements() throws Exception
        {
            TestContext context = TestContext.get();

            User user = context.getUser();
            assertNotNull("login before running this test", user);
            assertFalse("login before running this test", user.isGuest());

            Container c = JunitUtil.getTestContainer();

            purgeAnnouncements(c, false);

            int rowA;
            int rowResponse;
            {
                AnnouncementModel a = new AnnouncementModel();
                a.setTitle("new announcementModel");
                a.setBody("look at this");
                AnnouncementManager.insertAnnouncement(c, user, a, null);
                rowA = a.getRowId();
                assertTrue(0 != rowA);

                AnnouncementModel response = new AnnouncementModel();
                response.setParent(a.getEntityId());
                response.setTitle("response");
                response.setBody("bah");
                AnnouncementManager.insertAnnouncement(c, user, response, null);
                rowResponse = response.getRowId();
                assertTrue(0 != rowResponse);
            }

            {
                AnnouncementModel a = AnnouncementManager.getAnnouncement(c, rowA);
                assertNotNull(a);
                assertEquals("new announcementModel", a.getTitle());
                Collection<AnnouncementModel> responses = a.getResponses();
                assertEquals(1, responses.size());
                AnnouncementModel response = responses.iterator().next();
                assertEquals(a.getEntityId(), response.getParent());
                assertEquals("response", response.getTitle());
                assertEquals("bah", response.getBody());
            }

            {
                // this test makes more sense if/when getParent() return an AnnouncementModel
                AnnouncementModel response = AnnouncementManager.getAnnouncement(c, rowResponse);
                assertNotNull(response.getParent());
            }

            {
                AnnouncementManager.deleteAnnouncement(c, rowA);
                assertNull(AnnouncementManager.getAnnouncement(c, rowA));
            }

            // UNDONE: attachments, update, responses, ....

            purgeAnnouncements(c, true);
        }
    }

    // Not testing container scoping, but AbstractContainerScopingTest provides useful helper methods
    public static class UpdateTest extends AbstractContainerScopingTest
    {
        @Test
        public void testUpdateFields() throws Exception
        {
            // Create a new message as admin
            Container folder = JunitUtil.getTestContainer();
            AnnouncementModel insert = new AnnouncementModel();
            insert.setTitle("Test message update");
            insert.setBody("body");
            User admin = getAdmin();
            final AnnouncementModel model = AnnouncementManager.insertAnnouncement(folder, admin, insert, null, false);
            Date created = model.getCreated();
            String entityId = model.getEntityId();

            // GH Issue #1461: Users should not be able to override EntityId, Created, CreatedBy, Modified, or
            // ModifiedBy properties. Create new Reader and attempt to override the model properties and update.
            // This simulates values coming from URL parameters.
            Calendar calendar = new GregorianCalendar(1999, Calendar.SEPTEMBER, 9);
            Date bogusDate = calendar.getTime();
            User reader = createUserInRole(folder, ReaderRole.class);
            // Entity.setEntityId() should block setting a new EntityId
            Assert.assertThrows(IllegalStateException.class, () -> model.setEntityId(GUID.makeGUID()));
            model.setCreatedBy(reader.getUserId());
            model.setCreated(bogusDate);
            model.setModifiedBy(reader.getUserId());
            model.setModified(bogusDate);
            Thread.sleep(10); // Quick sleep to ensure Modified > Created, even on a very fast test run
            AnnouncementManager.updateAnnouncement(folder, getAdmin(), model.getRowId(), model, List.of());

            // Re-select updated model
            AnnouncementModel updated = AnnouncementManager.getAnnouncement(folder, model.getRowId());
            assertNotNull(updated);
            assertEquals(entityId, updated.getEntityId());                         // EntityId hasn't changed
            assertEquals(admin.getUserId(), updated.getCreatedBy());               // CreatedBy hasn't changed
            assertEquals(created, updated.getCreated());                           // Created hasn't changed
            assertEquals(admin.getUserId(), updated.getModifiedBy());              // ModifiedBy hasn't changed
            assertNotEquals(bogusDate, updated.getModified());                     // Modified is not our bogus value
            assertTrue(updated.getModified().compareTo(updated.getCreated()) > 0); // Modified > Created

            AnnouncementManager.deleteAnnouncement(updated);
        }
    }

    public static class NotificationEmailTemplate extends UserOriginatedEmailTemplate
    {
        protected static final String DEFAULT_SUBJECT = "^messageSubject^";
        protected static final String DEFAULT_DESCRIPTION = "Message board notification for individual new post";
        protected static final String NAME = "Message board notification";
        protected static final String BODY_PATH = "/org/labkey/announcements/emailNotification.txt";

        private EmailNotificationBean notificationBean = null;
        private String reasonForEmail = "";
        private String attachments = "";
        private String messageUrl = "";
        private String emailPreferencesURL = "";

        public NotificationEmailTemplate()
        {
            super(NAME, DEFAULT_DESCRIPTION, DEFAULT_SUBJECT, loadBody(), ContentType.HTML, Scope.SiteOrFolder);
        }

        @Override
        public @Nullable String renderTextBody(Container c)
        {
            if (notificationBean != null &&
                    notificationBean.announcementModel != null &&
                    WikiRendererType.HTML.name().equals(notificationBean.announcementModel.getRendererType()))
            {
                // We don't support flattening HTML source messages into a plain text version, so just send a
                // fixed value for the replacement. Including the plain text version is mostly to help improve our
                // spam filtering scores. See issues 38578 and 36734.
                return "Plain text version unavailable, please refer to the HTML version of this email.";
            }

            return super.renderTextBody(c);
        }

        @Override
        protected void addCustomReplacements(Replacements replacements)
        {
            super.addCustomReplacements(replacements);

            replacements.add("createdByUser", String.class, "User that generated the message", ContentType.HTML, c -> {
                if (notificationBean == null)
                    return null;

                return getUserDetailsLink(c, notificationBean.recipient,  notificationBean.announcementModel.getCreatedBy(),notificationBean.includeGroups, true).toString();
            });

            replacements.add("createdOrResponded", String.class, "Created or Responded to a message", ContentType.HTML, c -> {
                if (notificationBean == null)
                    return null;
                return notificationBean.announcementModel.getParent() != null ? " responded" : " created a new " + PageFlowUtil.filter(notificationBean.settings.getConversationName().toLowerCase());
            });

            replacements.add("messageDatetime", Date.class, "Date and time the message is created", ContentType.HTML, c -> {
                if (notificationBean == null)
                    return null;
                return notificationBean.announcementModel.getCreated();
            });

            replacements.add("messageUrl", String.class, "Link to the original message", ContentType.Plain, c -> messageUrl);

            replacements.add("messageBody", String.class, "Message content, formatted as HTML", ContentType.HTML, c -> {
                if (notificationBean == null)
                    return null;
                return notificationBean.body == null ? "" : notificationBean.body.toString();
            });

            replacements.add("messageBodyText", String.class, "Message content plain text", ContentType.Plain, c -> {
                if (notificationBean == null)
                    return null;
                return notificationBean.bodyText == null ? "" : notificationBean.bodyText;
            });

            replacements.add("messageSubject", String.class, "Message subject", ContentType.Plain, c ->
            {
                if (notificationBean == null)
                    return null;

                return notificationBean.messageSubject;
            });

            replacements.add("attachments", String.class, "Attachments for this message", ContentType.HTML, c -> attachments);
            replacements.add("reasonFooter", String.class, "Footer information explaining why user is receiving this message", ContentType.HTML, c -> reasonForEmail);
            replacements.add("emailPreferencesURL", String.class, "Link to allow users to configure their notification preferences", ContentType.Plain, c -> emailPreferencesURL);
        }

        private static String loadBody()
        {
            try
            {
                try (InputStream is = NotificationEmailTemplate.class.getResourceAsStream(BODY_PATH))
                {
                    return PageFlowUtil.getStreamContentsAsString(is);
                }
            }
            catch (IOException e)
            {
                throw UnexpectedException.wrap(e);
            }
        }

        public void init(EmailNotificationBean notification, User sender)
        {
            notificationBean = notification;
            setOriginatingUser(sender);
            initReason();
            initAttachments();
        }

        private void initReason()
        {
            StringBuilder sb = new StringBuilder();

            if (notificationBean.reason == EmailNotificationBean.Reason.signedUp)
            {
                sb.append("You have received this email because you are signed up to receive notifications about new posts to <a href=\"");
                sb.append(PageFlowUtil.filter(notificationBean.boardURL.getURIString()));
                sb.append("\">");
                sb.append(PageFlowUtil.filter(notificationBean.boardPath));
                sb.append("</a> at <a href=\"");
                sb.append(PageFlowUtil.filter(notificationBean.siteURL));
                sb.append("\">");
                sb.append(PageFlowUtil.filter(notificationBean.siteURL));
                sb.append("</a>. If you no longer wish to receive these notifications you can <a href=\"");
                sb.append(PageFlowUtil.filter(notificationBean.removeURL.getURIString()));
                sb.append("\">change your email preferences</a>.");
            }
            else
            {
                sb.append("<p>You have received this email because you are on the member list for this ");
                sb.append(PageFlowUtil.filter(notificationBean.settings.getConversationName().toLowerCase()));
                sb.append(". You must login to respond to this message. If you no longer wish to receive these notifications you can remove yourself from the member list by ");
                sb.append("<a href=\"");
                sb.append(PageFlowUtil.filter(notificationBean.removeURL.getURIString()));
                sb.append("\">clicking here</a>.</p>");
            }

            reasonForEmail = sb.toString();
            emailPreferencesURL = notificationBean.removeURL.getURIString();
        }

        private void initAttachments()
        {
            AnnouncementModel announcementModel = notificationBean.announcementModel;
            if (announcementModel == null)
                return;

            StringBuilder sb = new StringBuilder();
            String separator = "";

            if (!announcementModel.getAttachments().isEmpty())
            {
                sb.append("Attachments: ");
                for (Attachment attachment : announcementModel.getAttachments())
                {
                    ActionURL downloadURL = AnnouncementsController.getDownloadURL(announcementModel, attachment.getName());
                    sb.append(separator);
                    separator = ", ";
                    sb.append("<a href=\"").append(PageFlowUtil.filter(downloadURL.getURIString())).append("\">").append(PageFlowUtil.filter(attachment.getName())).append("</a>");
                }
            }
            attachments = sb.toString();
            messageUrl = announcementModel.getParent() == null ? notificationBean.threadURL.getURIString() : notificationBean.threadParentURL.getURIString();
        }
    }

    public static class EmailNotificationBean
    {
        private final User recipient;
        private final ActionURL threadURL;
        private final ActionURL threadParentURL;
        private String messageSubject;
        private final String boardPath;
        private final ActionURL boardURL;
        private final String siteURL;
        private final AnnouncementModel announcementModel;
        private final AnnouncementModel parentModel;
        private final boolean isResponse;
        private final HtmlString body;
        private final String bodyText;
        private final Settings settings;
        private final ActionURL removeURL;
        private final Reason reason;
        private final boolean includeGroups;

        public enum Reason { signedUp, memberList }

        public EmailNotificationBean(Container c,
                                     User recipient, Settings settings, @NotNull Permissions perm, AnnouncementModel parent,
                                     AnnouncementModel a, boolean isResponse, ActionURL removeURL, WikiRendererType currentRendererType, EmailNotificationBean.Reason reason)
        {
            DiscussionSrcTypeProvider typeProvider = AnnouncementService.get().getDiscussionSrcTypeProvider(a.getDiscussionSrcEntityType());
            if (typeProvider != null)
            {
                String parentBody = null;
                AnnouncementModel annParent = AnnouncementManager.getAnnouncement(c, a.getParent());
                if (annParent != null)
                    parentBody = annParent.getBody();
                this.messageSubject = typeProvider.getEmailSubject(c, UserManager.getUser(a.getCreatedBy()), a.getRowId(), a.getDiscussionSrcIdentifier(), a.getBody(), a.getTitle(), parentBody);
            }
            if (this.messageSubject == null)
                this.messageSubject = StringUtils.trimToEmpty(isResponse ? "RE: " + (StringUtils.isNotBlank(a.getTitle()) ? a.getTitle() : parent.getTitle()) : a.getTitle());

            this.recipient = recipient;
            this.threadURL = AnnouncementsController.getThreadURL(c, recipient, a);
            this.threadParentURL = AnnouncementsController.getThreadURL(c, recipient, parent);
            this.boardPath = c.getPath();
            this.boardURL = AnnouncementsController.getBeginURL(c);
            this.siteURL = ActionURL.getBaseServerURLWithContextPath();
            this.announcementModel = a;
            this.parentModel = parent;
            this.isResponse = isResponse;
            this.removeURL = removeURL;
            this.settings = settings;
            this.reason = reason;
            this.includeGroups = perm.includeGroups();
            this.bodyText = a.getBody();
            if (settings.isSecureWithEmailOn() || settings.isSecureOff())
            {
                WikiRenderingService renderingService = WikiRenderingService.get();
                this.body = renderingService.getFormattedHtml(currentRendererType, a.getBody(), "Announcement " + a.getRowId() + " in " + a.getContainerPath());
            }
            else
            {
                this.body = HtmlString.EMPTY_STRING;
            }
        }
    }
}
