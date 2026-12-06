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
package org.labkey.announcements.model;

import jakarta.mail.Message;
import jakarta.mail.internet.InternetAddress;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import org.labkey.announcements.AnnouncementsController;
import org.labkey.api.announcements.CommSchema;
import org.labkey.api.announcements.api.AnnouncementService;
import org.labkey.api.announcements.api.DiscussionSrcTypeProvider;
import org.labkey.api.data.Container;
import org.labkey.api.data.ContainerManager;
import org.labkey.api.data.CoreSchema;
import org.labkey.api.data.SQLFragment;
import org.labkey.api.data.SqlSelector;
import org.labkey.api.message.digest.MessageDigest;
import org.labkey.api.security.User;
import org.labkey.api.security.UserManager;
import org.labkey.api.util.ConfigurationException;
import org.labkey.api.util.DateUtil;
import org.labkey.api.util.HtmlString;
import org.labkey.api.util.MailHelper;
import org.labkey.api.util.PageFlowUtil;
import org.labkey.api.util.UnexpectedException;
import org.labkey.api.util.emailTemplate.EmailTemplate;
import org.labkey.api.util.emailTemplate.EmailTemplateService;
import org.labkey.api.view.ActionURL;

import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Date;
import java.util.List;
import java.util.stream.Stream;

import static org.labkey.announcements.model.AnnouncementManager.SHOULD_SEND_ANNOUNCEMENT_NOTIFICATION;

/**
 * User: klum
 * Date: Jan 13, 2011
 * Time: 5:29:04 PM
 */
public class AnnouncementDigestProvider implements MessageDigest.Provider
{
    private static final CommSchema _comm = CommSchema.getInstance();
    private static final CoreSchema _core = CoreSchema.getInstance();
    private static final Logger _log = LogManager.getLogger(AnnouncementDigestProvider.class);

    // Retrieve from this container all messages with a body or attachments that were marked as "approved" during the given
    // timespan. Messages are grouped by thread and threads are sorted by earliest post within each thread.
    private static SQLFragment getRecentAnnouncementsSql(Container c, Date min, Date max)
    {
        return SQLFragment.unsafe("SELECT annModel.* FROM\n" +
            "\t(\n" +
            "\tSELECT Thread, MIN(Approved) AS Earliest FROM\n" +
            "\t\t(SELECT Approved, CASE WHEN Parent IS NULL THEN EntityId ELSE Parent END AS Thread FROM ").append(_comm.getTableInfoAnnouncements()).unsafeAppend(" annModel LEFT OUTER JOIN\n" +
            "\t\t\t(SELECT DISTINCT Parent AS DocParent FROM ").append(_core.getTableInfoAttachmentPointers()).unsafeAppend(") doc ON annModel.EntityId = DocParent\n" +
            "\t\t\tWHERE Container = ? AND Approved >= ? AND Approved < ? AND (Body IS NOT NULL OR DocParent IS NOT NULL)) x\n" +
            "\tGROUP BY Thread\n" +
            "\t) X LEFT OUTER JOIN ", c, min, max).append(_comm.getTableInfoAnnouncements()).unsafeAppend(" annModel ON Parent = Thread OR EntityId = Thread LEFT OUTER JOIN\n" +
            "\t\t(SELECT DISTINCT Parent AS DocParent FROM ").append(_core.getTableInfoAttachmentPointers()).unsafeAppend(") doc ON annModel.EntityId = DocParent\n" +
            "WHERE Container = ? AND Approved >= ? AND Approved < ? AND (Body IS NOT NULL OR DocParent IS NOT NULL)\n" +
            "ORDER BY Earliest, Thread, Approved", c, min, max);
    }

    @Override
    public void sendDigestForAllContainers(Date start, Date end) throws Exception
    {
        SQLFragment sql = new SQLFragment()
            .SELECT_DISTINCT().unsafeAppend("Container")
            .FROM().append(_comm.getTableInfoAnnouncements())
            .WHERE().unsafeAppend("Approved >= ?", start)
            .AND().unsafeAppend("Approved < ?", end);
        Collection<String> containerIds = new SqlSelector(_comm.getSchema(), sql).getCollection(String.class);

        for (String id : containerIds)
        {
            Container c = ContainerManager.getForId(id);
            if (c != null)
                sendDigest(c, start, end);
        }
    }

    private void sendDigest(Container c, Date start, Date end) throws Exception
    {
        Settings settings = AnnouncementManager.getMessageBoardSettings(c);
        Collection<AnnouncementModel> announcements = getRecentAnnouncementsInContainer(c, start, end);

        DailyDigestEmailPrefsSelector sel = new DailyDigestEmailPrefsSelector(c);

        for (User recipient : sel.getNotificationCandidates())
        {
            List<AnnouncementModel> announcementsForRecipient = new ArrayList<>(announcements.size());

            for (AnnouncementModel ann : announcements)
                if (sel.shouldSend(ann, recipient))
                    announcementsForRecipient.add(ann);

            if (!announcementsForRecipient.isEmpty())
            {
                Permissions perm = AnnouncementsController.getPermissions(c, recipient, settings);
                MailHelper.MultipartMessage m = getDailyDigestMessage(c, settings, perm, announcementsForRecipient, recipient);

                try
                {
                    MailHelper.send(m, null, c);
                }
                catch (ConfigurationException e)
                {
                    // Just record these exceptions to the local log (don't send to mothership)
                    _log.error(e.getMessage());
                }
            }
        }
    }

    private static Collection<AnnouncementModel> getRecentAnnouncementsInContainer(Container c, Date min, Date max)
    {
        try (Stream<AnnouncementModel> announcementStream = new SqlSelector(_comm.getSchema(), getRecentAnnouncementsSql(c, min, max)).uncachedStream(AnnouncementModel.class))
        {
            return announcementStream
                .filter(SHOULD_SEND_ANNOUNCEMENT_NOTIFICATION)
                .toList();
        }
    }

    private static MailHelper.MultipartMessage getDailyDigestMessage(Container c, Settings settings, Permissions perm, List<AnnouncementModel> announcementModels, User recipient) throws Exception
    {
        DailyDigestBean bean = new DailyDigestBean(c, recipient, settings, perm, announcementModels);
        DailyDigestEmailTemplate template = EmailTemplateService.get().getEmailTemplate(DailyDigestEmailTemplate.class, c);
        template.init(bean);

        MailHelper.MultipartMessage message = MailHelper.createMultipartMessage();
        template.renderAllToMessage(message, c);
        message.setRecipient(Message.RecipientType.TO, new InternetAddress(recipient.getEmail()));

        return message;
    }

    public static class DailyDigestEmailTemplate extends EmailTemplate
    {
        protected static final String DEFAULT_SUBJECT = "New posts to ^folderPath^";
        protected static final String DEFAULT_DESCRIPTION = "Message board daily digest notification";
        protected static final String NAME = "Message board daily digest";
        protected static final String BODY_PATH = "/org/labkey/announcements/dailyDigest.txt";

        private DailyDigestBean dailyDigestBean = null;
        private String reasonForEmail;
        private String posts;

        public DailyDigestEmailTemplate()
        {
            super(NAME, DEFAULT_DESCRIPTION, DEFAULT_SUBJECT, loadBody(), ContentType.HTML, Scope.SiteOrFolder);
        }

        private static String loadBody()
        {
            try
            {
                try (InputStream is = DailyDigestEmailTemplate.class.getResourceAsStream(BODY_PATH))
                {
                    return PageFlowUtil.getStreamContentsAsString(is);
                }
            }
            catch (IOException e)
            {
                throw UnexpectedException.wrap(e);
            }
        }

        public void init(DailyDigestBean bean)
        {
            this.dailyDigestBean = bean;
            initReason();
            initPosts();
        }

        @Override
        protected void addCustomReplacements(Replacements replacements)
        {
            replacements.add("postList", String.class, "List of new posts", ContentType.HTML, c -> posts);
            replacements.add("reasonFooter", String.class, "Footer message explaining why user is receiving this digest", ContentType.HTML, c -> reasonForEmail);
        }

        private void initReason()
        {
            String sb = "You have received this email because you are signed up for a daily digest of new posts to <a href=\"" +
                    PageFlowUtil.filter(dailyDigestBean.boardURL.getURIString()) +
                    "\">" +
                    PageFlowUtil.filter(dailyDigestBean.boardPath) +
                    "</a> at <a href=\"" +
                    PageFlowUtil.filter(dailyDigestBean.siteUrl) +
                    "\">" +
                    PageFlowUtil.filter(dailyDigestBean.siteUrl) +
                    "</a>. If you no longer wish to receive these notifications, please <a href=\"" +
                    PageFlowUtil.filter(dailyDigestBean.removeURL.getURIString()) +
                    "\">change your email preferences</a>.";

            reasonForEmail = sb;
        }

        private void initPosts()
        {
            StringBuilder sb = new StringBuilder();
            String previousThread = null;
            ActionURL threadURL = null;

            for (AnnouncementModel ann : dailyDigestBean.announcementModels)
            {
                if (null == ann.getParent() || !ann.getParent().equals(previousThread))
                {
                    if (null == ann.getParent())
                        previousThread = ann.getEntityId();
                    else
                        previousThread = ann.getParent();

                    if (null != threadURL)
                    {
                        sb.append("<tr><td><a href=\"")
                            .append(threadURL.getURIString())
                            .append("\">View this ")
                            .append(PageFlowUtil.filter(dailyDigestBean.conversationName))
                            .append("</a></td></tr>");
                    }

                    threadURL = AnnouncementsController.getThreadURL(dailyDigestBean.c, previousThread, ann.getRowId());
                    sb.append("<tr><td>&nbsp;</td></tr><tr style=\"background:#F4F4F4;\"><td colspan=\"2\" style=\"border: solid 1px #808080\">");
                    DiscussionSrcTypeProvider typeProvider = AnnouncementService.get().getDiscussionSrcTypeProvider(ann.getDiscussionSrcEntityType());
                    if (typeProvider != null)
                    {
                        String parentBody = null;
                        AnnouncementModel annParent = AnnouncementManager.getAnnouncement(ann.lookupContainer(), ann.getParent());
                        if (annParent != null)
                            parentBody = annParent.getBody();
                        String emailSubject = typeProvider.getEmailSubject(ann.lookupContainer(), UserManager.getUser(ann.getCreatedBy()), ann.getRowId(), ann.getDiscussionSrcIdentifier(), ann.getBody(), ann.getTitle(), parentBody);
                        sb.append(PageFlowUtil.filter(emailSubject)).append("</td></tr>");
                    }
                    else
                    {
                        sb.append(PageFlowUtil.filter(ann.getTitle())).append("</td></tr>");
                    }
                }

                int attachmentCount = ann.getAttachments().size();
                sb.append("<tr><td>");
                sb.append(AnnouncementManager.getUserDetailsLink(ann.lookupContainer(), dailyDigestBean.recipient, ann.getCreatedBy(), dailyDigestBean.includeGroups, true));

                if (null == ann.getParent())
                {
                    sb.append(" created this ");
                    sb.append(PageFlowUtil.filter(dailyDigestBean.conversationName));
                }
                else
                {
                    sb.append(" responded");
                }
                sb.append(" at ");

                // Always filter formatted dates in HTML, #30986
                sb.append(PageFlowUtil.filter(DateUtil.formatDateTime(dailyDigestBean.c, ann.getCreated())));

                if (attachmentCount > 0)
                {
                    sb.append(" and attached ");
                    sb.append(attachmentCount);
                    sb.append(" document");
                    if (attachmentCount > 1)
                        sb.append("s");
                }

                if (dailyDigestBean.settings.isSecureOff() || dailyDigestBean.settings.isSecureWithEmailOn())
                {
                    HtmlString body = ann.getFormattedHtml();
                    sb.append("<tr><td style=\"padding-left:35px;\">");
                    sb.append(body.toString());
                    sb.append("</td></tr>");
                }
            }

            if (null != threadURL)
            {
                sb.append("<tr><td><a href=\"");
                sb.append(threadURL.getURIString());
                sb.append("\">View this ");
                sb.append(PageFlowUtil.filter(dailyDigestBean.conversationName));
                sb.append("</a></td></tr>");
            }
            posts = sb.toString();
        }
    }

    public static class DailyDigestBean
    {
        private final Container c;
        private final User recipient;
        private final List<AnnouncementModel> announcementModels;
        private final String conversationName;
        private final Settings settings;
        private final ActionURL boardURL;
        private final String boardPath;
        private final String siteUrl;
        private final ActionURL removeURL;
        private final boolean includeGroups;

        public DailyDigestBean(Container c, User recipient, Settings settings, Permissions perm, List<AnnouncementModel> announcementModels)
        {
            this.c = c;
            this.recipient = recipient;
            this.conversationName = settings.getConversationName().toLowerCase();
            this.settings = settings;
            this.announcementModels = announcementModels;
            this.boardPath = c.getPath();
            this.boardURL = AnnouncementsController.getBeginURL(c);
            this.siteUrl = ActionURL.getBaseServerURLWithContextPath();
            this.removeURL = new ActionURL(AnnouncementsController.EmailPreferencesAction.class, c);
            this.includeGroups = perm.includeGroups();
        }
    }
}

