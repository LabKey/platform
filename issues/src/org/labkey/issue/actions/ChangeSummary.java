/*
 * Copyright (c) 2016-2026 LabKey Corporation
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
package org.labkey.issue.actions;

import org.apache.commons.beanutils.ConversionException;
import org.apache.commons.lang3.StringUtils;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import org.jetbrains.annotations.Nullable;
import org.labkey.api.action.NullSafeBindException;
import org.labkey.api.admin.notification.Notification;
import org.labkey.api.admin.notification.NotificationService;
import org.labkey.api.attachments.AttachmentFile;
import org.labkey.api.collections.CaseInsensitiveHashSet;
import org.labkey.api.collections.NamedObject;
import org.labkey.api.data.ColumnInfo;
import org.labkey.api.data.CompareType;
import org.labkey.api.data.Container;
import org.labkey.api.data.ContainerManager;
import org.labkey.api.data.DataRegion;
import org.labkey.api.data.ForeignKey;
import org.labkey.api.data.MultiValuedForeignKey;
import org.labkey.api.data.RenderContext;
import org.labkey.api.data.SimpleFilter;
import org.labkey.api.data.TableInfo;
import org.labkey.api.data.TableSelector;
import org.labkey.api.exp.PropertyType;
import org.labkey.api.exp.property.Domain;
import org.labkey.api.exp.property.DomainProperty;
import org.labkey.api.exp.property.DomainUtil;
import org.labkey.api.exp.property.Lookup;
import org.labkey.api.issues.Issue;
import org.labkey.api.issues.IssueService;
import org.labkey.api.issues.IssuesListDefService;
import org.labkey.api.issues.IssuesSchema;
import org.labkey.api.issues.RestrictedIssueProvider;
import org.labkey.api.query.FieldKey;
import org.labkey.api.query.PdLookupForeignKey;
import org.labkey.api.query.QueryService;
import org.labkey.api.query.SchemaKey;
import org.labkey.api.query.UserSchema;
import org.labkey.api.security.AuthenticationManager;
import org.labkey.api.security.User;
import org.labkey.api.security.UserManager;
import org.labkey.api.security.ValidEmail;
import org.labkey.api.security.permissions.ReadPermission;
import org.labkey.api.settings.OptionalFeatureService;
import org.labkey.api.util.ConfigurationException;
import org.labkey.api.util.DateUtil;
import org.labkey.api.util.ExceptionUtil;
import org.labkey.api.util.HtmlString;
import org.labkey.api.util.JunitUtil;
import org.labkey.api.util.MailHelper;
import org.labkey.api.util.PageFlowUtil;
import org.labkey.api.util.TestContext;
import org.labkey.api.util.emailTemplate.EmailTemplateService;
import org.labkey.api.view.ActionURL;
import org.labkey.api.view.ViewBackgroundInfo;
import org.labkey.api.view.ViewContext;
import org.labkey.api.wiki.WikiRendererType;
import org.labkey.api.wiki.WikiRenderingService;
import org.labkey.issue.CustomColumnConfiguration;
import org.labkey.issue.IssueUpdateEmailTemplate;
import org.labkey.issue.IssuesController;
import org.labkey.issue.model.CustomColumn;
import org.labkey.issue.model.IssueListDef;
import org.labkey.issue.model.IssueManager;
import org.labkey.issue.model.IssueObject;
import org.labkey.issue.query.IssueDefDomainKind;

import org.junit.AfterClass;
import org.junit.Assert;
import org.junit.BeforeClass;
import org.junit.Test;
import jakarta.mail.Address;
import jakarta.mail.Message;
import jakarta.mail.MessagingException;
import jakarta.mail.internet.AddressException;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.Date;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeSet;
import java.util.stream.Collectors;

/**
 * Created by klum on 5/10/2016.
 */
public class ChangeSummary
{
    private static final Logger _log = LogManager.getLogger(ChangeSummary.class);

    private final IssueObject.CommentObject _comment;
    private final String _textChanges;
    private final String _summary;

    private final IssueListDef _issueListDef;
    private final IssueObject _issue;
    private final IssueObject _prevIssue;
    private final Issue.action _action;
    private final Map<String, Object> _issueProperties;

    private static final Set<String> _standardFields = new CaseInsensitiveHashSet();

    static
    {
        _standardFields.add("Title");
        _standardFields.add("Status");
        _standardFields.add("AssignedTo");
        _standardFields.add("Notify");
        _standardFields.add("Type");
        _standardFields.add("Area");
        _standardFields.add("Priority");
        _standardFields.add("Milestone");
        _standardFields.add("Related");
        _standardFields.add("Folder");
    }

    private ChangeSummary(IssueListDef issueListDef, IssueObject issue, IssueObject prevIssue, IssueObject.CommentObject comment,
                          String textChanges, String summary, Issue.action action, Map<String, Object> issueProperties)
    {
        _issueListDef = issueListDef;
        _issue = issue;
        _prevIssue = prevIssue;
        _comment = comment;
        _textChanges = textChanges;
        _summary = summary;
        _action = action;
        _issueProperties = issueProperties;
    }

    public IssueObject.CommentObject getComment()
    {
        return _comment;
    }

    public String getTextChanges()
    {
        return _textChanges;
    }

    public String getSummary()
    {
        return _summary;
    }

    static public ChangeSummary createChangeSummary(IssueListDef issueListDef, IssueObject issue, IssueObject previous, @Nullable IssueObject duplicateOf,
                                                    Container container,
                                                    User user,
                                                    Issue.action action,
                                                    String comment,
                                                    CustomColumnConfiguration ccc)
    {
        StringBuilder sbHTMLChanges = new StringBuilder();
        StringBuilder sbTextChanges = new StringBuilder();
        String summary = null;
        Map<String, Object> issueProperties = new HashMap<>();

        if (Issue.action.insert != action && Issue.action.update != action)
        {
            summary = action.name();

            if (Issue.action.resolve == action)
            {
                if (issue.getResolution() != null)
                {
                    // Add the resolution; e.g. "resolve as Fixed"
                    summary += " as " + issue.getResolution();
                }
                if (duplicateOf != null)
                    summary += " of " + duplicateOf.getIssueId();
            }

            // GitHub Kanban #1946: encode summary, which includes the issue resolution text
            sbHTMLChanges.append("<b>").append(PageFlowUtil.filter(summary));
            sbHTMLChanges.append("</b><br>\n");
        }

        // CONSIDER: write changes in wiki
        // CONSIDER: and postpone formatting until render
        if (null != previous)
        {
            // Keep track of whether this issue is new
            boolean newIssue = previous.getIssueId() == 0;

            String prevPriStringVal = previous.getProperty(IssueObject.Prop.priority);
            String priStringVal = issue.getProperty(IssueObject.Prop.priority);

            // issueChanges is not defined yet, but it leaves things flexible
            sbHTMLChanges.append("<table class=issues-Changes>");
            _appendColumnChange(sbHTMLChanges, sbTextChanges, "Title", previous.getTitle(), issue.getTitle(), ccc, newIssue, container);
            _appendColumnChange(sbHTMLChanges, sbTextChanges, "Status", previous.getStatus(), issue.getStatus(), ccc, newIssue, container);
            _appendColumnChange(sbHTMLChanges, sbTextChanges, "AssignedTo", newIssue ? null : previous.getAssignedToName(user), issue.getAssignedToName(user), ccc, newIssue, container);
            _appendColumnChange(sbHTMLChanges, sbTextChanges, "Notify",
                    StringUtils.join(previous.getNotifyListDisplayNames(null),";"),
                    StringUtils.join(issue.getNotifyListDisplayNames(null),";"),
                    ccc, newIssue, container);
            _appendColumnChange(sbHTMLChanges, sbTextChanges, "Type", previous.getProperty(IssueObject.Prop.type), issue.getProperty(IssueObject.Prop.type), ccc, newIssue, container);
            _appendColumnChange(sbHTMLChanges, sbTextChanges, "Area", previous.getProperty(IssueObject.Prop.area), issue.getProperty(IssueObject.Prop.area), ccc, newIssue, container);
            _appendColumnChange(sbHTMLChanges, sbTextChanges, "Priority", prevPriStringVal, priStringVal, ccc, newIssue, container);
            _appendColumnChange(sbHTMLChanges, sbTextChanges, "Milestone", previous.getProperty(IssueObject.Prop.milestone), issue.getProperty(IssueObject.Prop.milestone), ccc, newIssue, container);
            _appendColumnChange(sbHTMLChanges, sbTextChanges, "Related", previous.getRelated(), issue.getRelated(), ccc, newIssue, container);

            Map<String, Object> oldProps = previous.getProperties();
            UserSchema schema = QueryService.get().getUserSchema(user, container, IssuesSchema.SCHEMA_NAME);
            TableInfo table = schema.getTable(issueListDef.getName());
            if (table != null)
            {
                for (Map.Entry<String, Object> entry : issue.getProperties().entrySet())
                {
                    if (!_standardFields.contains(entry.getKey()))
                    {
                        Object oldValue = oldProps.get(entry.getKey());
                        Object newValue = entry.getValue();

                        issueProperties.put(entry.getKey(), newValue);
                        ColumnInfo col = table.getColumn(FieldKey.fromParts(entry.getKey()));
                        if (col != null && col.getFk() != null)
                        {
                            // if the column is a lookup, render the display column name versus the key : issue 27525
                            Map<String, String> displayValues = getLookupDisplayValues(col.getFk(), oldValue, newValue);
                            String ov = displayValues.get(String.valueOf(oldValue));
                            String nv = displayValues.get(String.valueOf(newValue));

                            oldValue = ov != null ? ov : oldValue;
                            newValue = nv != null ? nv : newValue;

                            issueProperties.put(entry.getKey(), newValue);
                        }

                        _appendCustomColumnChange(sbHTMLChanges, sbTextChanges, entry.getKey(), oldValue, newValue, ccc, newIssue, container);
                    }
                }
            }
            sbHTMLChanges.append("</table>\n");
        }

        //why we are wrapping issue comments in divs???
        StringBuilder formattedComment = new StringBuilder();
        formattedComment.append("<div class=\"wiki\">");
        formattedComment.append(sbHTMLChanges);
        //render issues as plain text with links
        WikiRenderingService renderingService = WikiRenderingService.get();
        HtmlString html = renderingService.getFormattedHtml(WikiRendererType.TEXT_WITH_LINKS, comment, "Issue change summary for issue " + issue.getIssueId() + " in " + issue.getContainerPath());
        formattedComment.append(html);
        formattedComment.append("</div>");

        return new ChangeSummary(issueListDef, issue, previous, issue.addComment(user, HtmlString.unsafe(formattedComment.toString())),
                sbTextChanges.toString(), summary, action, issueProperties);
    }

    /** Reads only the given keys: the lookup's full select list can be thousands of rows, sorted, on every save */
    static Map<String, String> getLookupDisplayValues(ForeignKey fk, Object... values)
    {
        TableInfo containerTable = fk instanceof PdLookupForeignKey pdFk ? pdFk.getContainerLookupTable() : null;
        TableInfo lookupTable = containerTable != null ? containerTable : fk.getLookupTableInfo();
        if (lookupTable == null)
            return Map.of();

        // A multi-valued FK reports the junction table's key and display names, not the target's
        boolean multiValued = fk instanceof MultiValuedForeignKey;
        String keyName = multiValued ? null : fk.getLookupColumnName();
        List<ColumnInfo> pkColumns = lookupTable.getPkColumns();
        ColumnInfo keyColumn = keyName != null ? lookupTable.getColumn(keyName) : pkColumns.size() == 1 ? pkColumns.getFirst() : null;
        String displayName = multiValued ? null : fk.getLookupDisplayName();
        ColumnInfo titleColumn = lookupTable.getColumn(displayName != null ? displayName : lookupTable.getTitleColumn());
        if (keyColumn == null || titleColumn == null)
            return Map.of();

        Set<Object> keys = new HashSet<>();
        for (Object value : values)
        {
            if (value == null || value instanceof Collection)
                continue;
            try
            {
                keys.add(keyColumn.getJdbcType().convert(value));
            }
            catch (ConversionException ignored)
            {
            }
        }
        if (keys.isEmpty())
            return Map.of();

        Map<String, String> displayValues = new HashMap<>();
        List<ColumnInfo> columns = keyColumn.equals(titleColumn) ? List.of(keyColumn) : List.of(keyColumn, titleColumn);
        int titleIndex = columns.size();
        new TableSelector(lookupTable, columns, new SimpleFilter(keyColumn.getFieldKey(), keys, CompareType.IN), null)
                .forEach(rs -> {
                    String key = rs.getString(1);
                    Container folder = containerTable != null ? ContainerManager.getForId(key) : null;
                    displayValues.put(key, folder != null ? folder.getPath() : rs.getString(titleIndex));
                });
        return displayValues;
    }

    private static void _appendCustomColumnChange(StringBuilder sbHtml, StringBuilder sbText, String internalFieldName, Object from, Object to, CustomColumnConfiguration ccc, boolean newIssue, Container container)
    {
        CustomColumn cc = ccc.getCustomColumn(internalFieldName);

        // Issue 41458 : for custom date-time fields, "from" does not come as Date and "to" comes as Date, so need to convert "from" to Date before Objects.equals
        if (to instanceof Date)
        {
            try
            {
                from =  new Date(DateUtil.parseDateTime(container, String.valueOf(from)));
            }
            catch (ClassCastException | ConversionException ignored)
            {
            }
        }
        // Record only fields with read permissions
        if (null != cc && cc.getPermission().equals(ReadPermission.class))
            _appendChange(sbHtml, sbText, cc.getCaption(), from, to, newIssue, container);
    }

    private static void _appendColumnChange(StringBuilder sbHTML, StringBuilder sbText, String fieldName, String from, String to, CustomColumnConfiguration ccc, boolean newIssue, Container container)
    {
        // Use custom caption if one is configured
        DomainProperty prop = ccc.getPropertyMap().get(fieldName);
        String caption = (prop != null && prop.getLabel() != null) ? prop.getLabel() : ColumnInfo.labelFromName(fieldName);

        _appendChange(sbHTML, sbText, caption, from, to, newIssue, container);
    }

    private static void _appendChange(StringBuilder sbHTML, StringBuilder sbText, String caption, Object from, Object to, boolean newIssue, Container container)
    {
        // Use custom caption if one is configured
        String encField = PageFlowUtil.filter(caption);

        if (!Objects.equals(from, to))
        {
            String fromStr = from instanceof Date ? DateUtil.formatDate(container, (Date) from) : null == from ? "" : String.valueOf(from);
            String toStr = to instanceof Date ? DateUtil.formatDate(container, (Date) to) : null == to ? "" : String.valueOf(to);
            sbText.append(encField);
            if (newIssue)
            {
                sbText.append(" set");
            }
            else
            {
                sbText.append(" changed from ");
                sbText.append(StringUtils.isEmpty(fromStr) ? "blank" : "\"" + from + "\"");
            }
            sbText.append(" to ");
            sbText.append(StringUtils.isEmpty(toStr) ? "blank" : "\"" + to + "\"");
            sbText.append("\n");
            String encFrom = PageFlowUtil.filter(fromStr);
            String encTo = PageFlowUtil.filter(toStr);
            sbHTML.append("<tr><td>").append(encField).append("</td><td>").append(encFrom).append("</td><td>&raquo;</td><td>").append(encTo).append("</td></tr>\n");
        }
    }

    public static IssueObject relatedIssueCommentHandler(int issueId, int relatedIssueId, User user, boolean drop)
    {
        StringBuilder sb = new StringBuilder();
        IssueObject relatedIssue = IssueManager.getIssue(null, user, relatedIssueId);
        if (null != relatedIssue)
        {
            Set<Integer> prevRelated = relatedIssue.getRelatedIssues();
            Set<Integer> newRelated = new TreeSet<>(prevRelated);

            if (drop)
                newRelated.remove(Integer.valueOf(issueId));
            else
                newRelated.add(issueId);

            if (!prevRelated.equals(newRelated))
            {
                sb.append("<div class=\"wiki\"><table class=issues-Changes>");
                sb.append(String.format("<tr><td>Related</td><td>%s</td><td>&raquo;</td><td>%s</td></tr>", StringUtils.join(prevRelated, ", "), StringUtils.join(newRelated, ", ")));
                sb.append("</table></div>");

                relatedIssue.addComment(user, HtmlString.unsafe(sb.toString()));
            }

            relatedIssue.setRelatedIssues(newRelated);

            return relatedIssue;
        }
        return null;
    }

    public void sendUpdateEmail(Container container, User user, String comment, ActionURL detailsURL, String change,
                                List<AttachmentFile> attachments)
    {
        // Skip the email if no comment and no public fields have changed, #17304
        String fieldChanges = getTextChanges();

        if (fieldChanges.isEmpty() && StringUtils.isEmpty(comment) && attachments.isEmpty())
            return;

        final Set<User> allAddresses = getUsersToEmail(container, user, _issue, _prevIssue, _action);
        MailHelper.BulkEmailer emailer = new MailHelper.BulkEmailer(user);
        RestrictedIssueProvider provider = IssuesListDefService.get().getRestrictedIssueProvider();

        for (User recipient : allAddresses)
        {
            boolean hasPermission = container.hasPermission(recipient, ReadPermission.class);
            if (!hasPermission)
                continue;

            if (provider != null)
            {
                // don't send notification emails if the user does not have access
                if (!provider.hasPermission(recipient, _issue, Collections.emptyList(), new ArrayList<>()))
                    continue;
            }

            String to = recipient.getEmail();
            try
            {
                IssueObject.CommentObject lastComment = _issue.getLastComment();
                String messageId = "<" + _issue.getEntityId() + "." + lastComment.getCommentId() + "@" + AuthenticationManager.getDefaultDomain() + ">";
                String references = messageId + " <" + _issue.getEntityId() + "@" + AuthenticationManager.getDefaultDomain() + ">";
                MailHelper.MultipartMessage m = MailHelper.createMultipartMessage();
                m.addRecipients(Message.RecipientType.TO, MailHelper.createAddressArray(to));
                Address[] addresses = m.getAllRecipients();

                if (addresses != null && addresses.length > 0)
                {
                    IssueUpdateEmailTemplate template = EmailTemplateService.get().getEmailTemplate(IssueUpdateEmailTemplate.class, container);
                    template.init(_issue, detailsURL, change, comment, fieldChanges, allAddresses, attachments, recipient, _issueProperties);

                    m.setSubject(template.renderSubject(container));
                    template.renderSenderToMessage(m, container);
                    m.setHeader("References", references);

                    // support for plain text only if configured via the multipart boundary
                    if (template.hasMultipleContentTypes())
                        m.setTextContent(template.renderTextBody(container));

                    // html body plus some additional content
                    String html = "<html><head></head><body>" +
                            template.renderHtmlBody(container) +
                            "<div itemscope itemtype=\"http://schema.org/EmailMessage\">\n" +
                            "  <div itemprop=\"action\" itemscope itemtype=\"http://schema.org/ViewAction\">\n" +
                            "    <link itemprop=\"url\" href=\"" + PageFlowUtil.filter(detailsURL) + "\"></link>\n" +
                            "    <meta itemprop=\"name\" content=\"View Commit\"></meta>\n" +
                            "  </div>\n" +
                            "  <meta itemprop=\"description\" content=\"View this " + PageFlowUtil.filter(IssueManager.getEntryTypeNames(container, _issueListDef.getName()).singularName) + "\"></meta>\n" +
                            "</div>\n" +
                            "</body></html>";
                    m.setEncodedHtmlContent(html);

                    emailer.addMessage(recipient.getEmail(), m);
                    Notification notification = createNotification(recipient, m,
                            "view " + IssueManager.getEntryTypeNames(container, _issueListDef.getName()).singularName,
                            new ActionURL(IssuesController.DetailsAction.class,container).addParameter("issueId", _issue.getIssueId()).getLocalURIString(false),
                            "issue:" + _issue.getIssueId(),
                            IssueObject.class.getName());

                    if (notification != null)
                    {
                        NotificationService.get().removeNotifications(container, notification.getObjectId(),
                                Collections.singletonList(notification.getType()), notification.getUserId());

                        NotificationService.get().addNotification(container, user, notification);
                    }
                }
            }
            catch (ConfigurationException | AddressException e)
            {
                _log.error("error sending update email to {}", to, e);
            }
            catch (Exception e)
            {
                _log.error("error sending update email to {}", to, e);
                ExceptionUtil.logExceptionToMothership(null, e);
            }
        }
        emailer.start();
    }

    /**
     * Create a notification object from the message object
     */
    @Nullable
    private static Notification createNotification(User notifyUser, MailHelper.MultipartMessage m, String linkText,
                                                   String linkURL, String id, String type) throws MessagingException
    {
        if (!OptionalFeatureService.get().isFeatureEnabled(NotificationService.EXPERIMENTAL_NOTIFICATION_MENU))
            return null;

        Notification notification = new Notification();
        notification.setActionLinkText(linkText);
        notification.setActionLinkURL(linkURL);
        notification.setObjectId(id);
        notification.setType(type);
        notification.setUserId(notifyUser.getUserId());
        notification.setContent(m.getSubject());

        return notification;
    }

    /**
     * Builds the list of email addresses for notification based on the user
     * preferences and the explicit notification list.
     */
    private static Set<User> getUsersToEmail(Container c, User user, IssueObject issue, IssueObject prevIssue, Issue.action action)
    {
        final Set<User> emailUsers = new HashSet<>();
        int assignedToPref = IssueManager.getUserEmailPreferences(c, issue.getAssignedTo());
        int assignedToPrev = prevIssue != null && prevIssue.getAssignedTo() != null ? prevIssue.getAssignedTo() : 0;
        int assignedToPrevPref = assignedToPrev != 0 ? IssueManager.getUserEmailPreferences(c, prevIssue.getAssignedTo()) : 0;
        int createdByPref = IssueManager.getUserEmailPreferences(c, issue.getCreatedBy());

        if (Issue.action.insert == action)
        {
            if ((assignedToPref & IssueManager.NOTIFY_ASSIGNEDTO_OPEN) != 0)
                safeAddEmailUsers(emailUsers, UserManager.getUser(issue.getAssignedTo()));
        }
        else
        {
            if ((assignedToPref & IssueManager.NOTIFY_ASSIGNEDTO_UPDATE) != 0)
                safeAddEmailUsers(emailUsers, UserManager.getUser(issue.getAssignedTo()));

            if ((assignedToPrevPref & IssueManager.NOTIFY_ASSIGNEDTO_UPDATE) != 0)
                safeAddEmailUsers(emailUsers, UserManager.getUser(prevIssue.getAssignedTo()));

            if ((createdByPref & IssueManager.NOTIFY_CREATED_UPDATE) != 0)
                safeAddEmailUsers(emailUsers, UserManager.getUser(issue.getCreatedBy()));
        }

        // add any users subscribed to this forum
        List<ValidEmail> subscribedEmails = IssueManager.getSubscribedUserEmails(c);
        for (ValidEmail email : subscribedEmails)
            safeAddEmailUsers(emailUsers, UserManager.getUser(email));

        // add any explicit notification list addresses
        List<ValidEmail> emails = issue.getNotifyListEmail();
        for (ValidEmail email : emails)
            safeAddEmailUsers(emailUsers, UserManager.getUser(email));

        boolean selfSpam = !((IssueManager.NOTIFY_SELF_SPAM & IssueManager.getUserEmailPreferences(c, user.getUserId())) == 0);
        if (selfSpam)
            safeAddEmailUsers(emailUsers, user);
        else
            emailUsers.remove(user);

        return emailUsers;
    }

    private static void safeAddEmailUsers(Set<User> users, User user)
    {
        if (user != null && user.isActive())
            users.add(user);
    }

    public static class TestCase extends Assert
    {
        private static final String LOOKUP_LIST_NAME = "changesummarylookups";
        private static final String FOLDER_LOOKUP_FIELD = "LinkedFolder";

        @BeforeClass
        public static void setUp() throws Exception
        {
            IssueManager.TestCase.setUp();
            deleteLookupList();

            User user = TestContext.get().getUser();
            IssueListDef def = new IssueListDef();
            def.setName(LOOKUP_LIST_NAME);
            def.setLabel(LOOKUP_LIST_NAME);
            def.setKind(IssueDefDomainKind.NAME);
            def.beforeInsert(user, JunitUtil.getTestContainer().getId());
            def = def.save(user);

            Domain domain = def.getDomain(user, true);
            assertNotNull(domain);
            DomainProperty prop = domain.addProperty();
            prop.setName(FOLDER_LOOKUP_FIELD);
            prop.setPropertyURI(DomainUtil.createUniquePropertyURI(domain.getTypeURI()));
            prop.setRangeURI(PropertyType.STRING.getTypeUri());
            prop.setLookup(new Lookup(null, SchemaKey.fromParts("core"), "Containers"));
            domain.save(user);
        }

        @AfterClass
        public static void tearDown()
        {
            deleteLookupList();
        }

        private static void deleteLookupList()
        {
            Container c = JunitUtil.getTestContainer();
            IssueListDef def = IssueManager.getIssueListDef(c, LOOKUP_LIST_NAME);
            if (def != null)
                IssueManager.deleteIssueListDef(def.getRowId(), c, TestContext.get().getUser());
        }

        @Test
        public void testSavedChangeShowsLookupDisplayValues()
        {
            User user = TestContext.get().getUser();
            Container c = JunitUtil.getTestContainer();
            Container home = ContainerManager.getHomeContainer();
            ViewContext context = new ViewContext(new ViewBackgroundInfo(c, user, null));

            IssueObject issue = new IssueObject();
            issue.setIssueDefName(LOOKUP_LIST_NAME);
            issue.setTitle("Lookup change summary");
            issue.setAssignedTo(user.getUserId());
            issue.setProperty(IssueObject.Prop.priority.name(), "3");
            issue.setProperty(FOLDER_LOOKUP_FIELD, c.getId());
            NullSafeBindException errors = new NullSafeBindException(issue, "issue");
            Issue inserted = IssueService.get().saveIssue(context, issue, Issue.action.insert, errors);
            assertFalse(errors.toString(), errors.hasErrors());
            assertNotNull(inserted);

            IssueObject update = IssueManager.getIssue(c, user, inserted.getIssueId());
            assertNotNull(update);
            update.setProperty(FOLDER_LOOKUP_FIELD, home.getId());
            update.setComment("Moved to home");
            assertNotNull(IssueService.get().saveIssue(context, update, Issue.action.update, errors));
            assertFalse(errors.toString(), errors.hasErrors());

            IssueObject saved = IssueManager.getIssue(c, user, inserted.getIssueId());
            assertNotNull(saved);
            String comments = saved.getCommentObjects().stream()
                    .map(comment -> comment.getHtmlComment().toString())
                    .collect(Collectors.joining("\n"));
            assertTrue(comments, comments.contains(c.getPath()));
            assertTrue(comments, comments.contains(home.getPath()));
            assertFalse("Change summary should show folder paths, not entity ids: " + comments, comments.contains(home.getId()));
        }

        @Test
        public void testLookupDisplayValuesMatchSelectList()
        {
            User user = TestContext.get().getUser();
            Container c = JunitUtil.getTestContainer();
            TableInfo table = QueryService.get().getUserSchema(user, c, IssuesSchema.SCHEMA_NAME).getTable(IssueListDef.DEFAULT_ISSUE_LIST_NAME);
            assertNotNull(table);
            RenderContext ctx = new RenderContext(new ViewContext(new ViewBackgroundInfo(c, user, null)));
            ctx.setMode(DataRegion.MODE_DETAILS);

            int checked = 0;
            for (ColumnInfo col : table.getColumns())
            {
                ForeignKey fk = col.getFk();
                if (fk == null || _standardFields.contains(col.getName()))
                    continue;
                for (NamedObject option : fk.getSelectList(ctx).stream().limit(20).toList())
                {
                    Map<String, String> displayValues = getLookupDisplayValues(fk, option.getName(), null);
                    assertEquals(col.getName() + " " + option.getName(), Objects.toString(option.getObject(), null), displayValues.get(option.getName()));
                    checked++;
                }
            }
            assertTrue("Expected lookup options to compare", checked > 0);
            ColumnInfo createdBy = table.getColumn("CreatedBy");
            assertNotNull(createdBy);
            assertEquals("Unconvertible keys should be skipped", Map.of(), getLookupDisplayValues(createdBy.getFk(), "not a key", null));
        }
    }
}
