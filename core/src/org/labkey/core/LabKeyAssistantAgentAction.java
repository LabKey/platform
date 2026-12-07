package org.labkey.core;

import org.apache.commons.io.IOUtils;
import org.apache.commons.lang3.StringUtils;
import org.apache.logging.log4j.Logger;
import org.jetbrains.annotations.Nullable;
import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.After;
import org.junit.Assert;
import org.junit.Before;
import org.junit.Test;
import org.labkey.api.data.Container;
import org.labkey.api.data.ContainerManager;
import org.labkey.api.mcp.AbstractAgentAction;
import org.labkey.api.mcp.ChatException;
import org.labkey.api.mcp.ChatHistoryService;
import org.labkey.api.mcp.McpContext;
import org.labkey.api.mcp.McpService;
import org.labkey.api.mcp.PromptForm;
import org.labkey.api.security.MutableSecurityPolicy;
import org.labkey.api.security.RequiresLogin;
import org.labkey.api.security.RequiresPermission;
import org.labkey.api.security.SecurityPolicyManager;
import org.labkey.api.security.User;
import org.labkey.api.security.permissions.ReadPermission;
import org.labkey.api.security.roles.ReaderRole;
import org.labkey.api.settings.AppProps;
import org.labkey.api.settings.OptionalFeatureService;
import org.labkey.api.util.AbortedRequestException;
import org.labkey.api.util.ConfigurationException;
import org.labkey.api.util.ExceptionUtil;
import org.labkey.api.util.GUID;
import org.labkey.api.util.JunitUtil;
import org.labkey.api.util.TestContext;
import org.labkey.api.util.logging.LogHelper;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.validation.BindException;
import org.springframework.validation.Errors;

import java.io.IOException;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.apache.commons.lang3.StringUtils.isBlank;
import static org.labkey.api.action.SpringActionController.ERROR_GENERIC;

@RequiresPermission(ReadPermission.class)
@RequiresLogin
public class LabKeyAssistantAgentAction extends AbstractAgentAction<PromptForm>
{
    private static final Logger LOG = LogHelper.getLogger(LabKeyAssistantAgentAction.class, "Labkey Assistant interactions");
    private static final String UNEXPECTED_ERROR_MESSAGE = "Request failed. Please try again.";
    private static final String PROMPT_RESOURCE = "org/labkey/core/prompts/LabKeyAssistant.md";
    private static final String CONTAINER_MESSAGE_TAG = "container_message";
    private static final String CONTAINER_MESSAGE_EXPLANATION = """
            - `%s`: The folder the user is in. It's sent with the first message and whenever the user moves to another folder. After a move, treat questions as being about the new folder, and don't rely on what you learned about the old one.
            """.formatted(openingTag(CONTAINER_MESSAGE_TAG));
    private static final String ASSISTANT_PROMPT_FORMAT_EXPLANATION = PROMPT_FORMAT_EXPLANATION +
            PROMPT_RESOURCES_EXPLANATION +
            CONTAINER_MESSAGE_EXPLANATION +
            USER_MESSAGE_EXPLANATION;

    @Override
    protected boolean usePromptResources()
    {
        return true;
    }

    @Override
    protected String getAgentName()
    {
        return LabKeyAssistantAgentAction.class.getName();
    }

    @Override
    protected String getServicePrompt()
    {
        try
        {
            return IOUtils.resourceToString(PROMPT_RESOURCE, null, LabKeyAssistantAgentAction.class.getClassLoader()) +
                    "\n## This server\n\nThis server is running LabKey version " + AppProps.getInstance().getReleaseVersion() + ".\n";
        }
        catch (IOException x)
        {
            throw new ConfigurationException("error loading resource", x);
        }
    }

    @Override
    protected String getPromptFormatExplanation()
    {
        return ASSISTANT_PROMPT_FORMAT_EXPLANATION;
    }

    @Override
    protected Set<String> getToolNames()
    {
        // This is a list of most tools. We're skipping tools like executeSQL right now because it returns rows of data,
        // which could potentially return PHI, and we don't want PHI leaking into the ChatHistory, even if it's a temp
        // table.
        return Set.of(
                "whereAmIWhoAmITalkingTo",
                "getMyPermissions",
                "getProductInfo",
                "listModules",
                "listContainers",
                "searchDocumentation",
                "retrieveDocument",
                "listResources",
                "readResource",
                "listSchemas",
                "listTables",
                "listColumns",
                "getSourceForSavedQuery",
                "validateSQL"
        );
    }

    @Override
    protected boolean recordsHistory()
    {
        return true;
    }

    @Override
    public void validateForm(PromptForm form, Errors errors)
    {
        if (!OptionalFeatureService.get().isFeatureEnabled(McpService.ENABLE_LABKEY_ASSISTANT))
        {
            errors.reject(ERROR_GENERIC, "LabKey Assistant is not enabled.");
            return;
        }

        super.validateForm(form, errors);
    }

    @Override
    public Object execute(PromptForm form, BindException errors) throws Exception
    {
        try (var _ = McpContext.withContext(getViewContext()))
        {
            McpContext.get().put(McpContext.AGENT_NAME_ATTR, getAgentName());

            String prompt = form.getPrompt();

            JSONObject escapeResponse = escapeResponse(prompt);
            if (null != escapeResponse)
                return escapeResponse;

            String composedPrompt = composePrompt(form);

            if (isBlank(composedPrompt))
            {
                return new JSONObject(Map.of(
                        "contentType", "text/plain",
                        "text", "🤷",
                        "conversationId", getConversationId(),
                        "success", Boolean.TRUE));
            }

            recordPrompt(prompt);

            try
            {
                return recordResponse(sendPrompt(composedPrompt));
            }
            catch (ChatException x)
            {
                return recordResponse(failureResponse(StringUtils.defaultIfBlank(x.getMessage(), UNEXPECTED_ERROR_MESSAGE)));
            }
            catch (AbortedRequestException x)
            {
                throw x;
            }
            catch (RuntimeException x)
            {
                // Answered rather than thrown so the client shows the same text that history replays
                ExceptionUtil.logExceptionToMothership(getViewContext().getRequest(), x);
                return recordResponse(failureResponse(UNEXPECTED_ERROR_MESSAGE));
            }
        }
    }

    private JSONObject sendPrompt(String prompt)
    {
        ChatClient chatSession = getChat(true);

        if (null == chatSession)
            return failureResponse("Service is not ready yet");

        List<McpService.MessageResponse> responses = McpService.get().sendMessageEx(chatSession, prompt);
        JSONArray segments = buildSegments(responses, LOG);

        return new JSONObject(Map.of(
                "success", Boolean.TRUE,
                "conversationId", getConversationId(),
                "segments", segments));
    }

    @Override
    protected Set<String> getReservedTagNames()
    {
        Set<String> names = new HashSet<>(super.getReservedTagNames());
        names.add(CONTAINER_MESSAGE_TAG);
        return names;
    }

    @Override
    protected void appendPromptPreamble(StringBuilder promptBuilder, PromptForm form)
    {
        super.appendPromptPreamble(promptBuilder, form);
        boolean firstTurn = isBlank(form.getConversationId());
        String previousContainerId = firstTurn ? null : ChatHistoryService.get().getLastPromptContainerId(getUser(), getConversationId());
        String containerChangeMessage = getContainerChangeMessage(previousContainerId, getContainer(), getUser());

        if (containerChangeMessage != null)
            promptBuilder.append(containerChangeMessage);
    }

    /**
     * Returns a message when the user has moved to another container since their last prompt.
     */
    static @Nullable String getContainerChangeMessage(@Nullable String previousContainerId, Container current, User user)
    {
        if (previousContainerId != null && previousContainerId.equals(current.getId()))
            return null;

        StringBuilder messageBuilder = new StringBuilder();
        String currentFolder = "the folder \"" + current.getPath() + "\"";

        if (previousContainerId == null)
        {
            messageBuilder.append("The user is in ").append(currentFolder).append(".");
        }
        else
        {
            // Name the old folder only if it still exists and the user can read it
            Container previous = ContainerManager.getForId(previousContainerId);
            messageBuilder.append("The user moved from ");

            if (previous != null && previous.hasPermission(user, ReadPermission.class))
                messageBuilder.append("the folder \"").append(previous.getPath()).append("\"");
            else
                messageBuilder.append("a folder they can no longer access");

            messageBuilder.append(" to ").append(currentFolder).append(" since their last message.");
        }

        return buildTag(CONTAINER_MESSAGE_TAG, messageBuilder.toString());
    }

    public static class TestCase extends Assert
    {
        private static final String FOLDER_NAME = "LabKeyAssistantTestCase";

        private final User _user = TestContext.get().getUser();
        private final Container _junit = JunitUtil.getTestContainer();

        @Before
        @After
        public void cleanup()
        {
            Container folder = ContainerManager.getForPath(_junit.getPath() + "/" + FOLDER_NAME);
            if (null != folder)
                ContainerManager.deleteAll(folder, _user);
        }

        @Test
        public void testNoMessageWithoutMove()
        {
            assertNull("Same folder", getContainerChangeMessage(_junit.getId(), _junit, _user));
        }

        @Test
        public void testFirstMessageNamesCurrentFolder()
        {
            assertEquals(buildTag(CONTAINER_MESSAGE_TAG, "The user is in the folder \"" + _junit.getPath() + "\"."),
                    getContainerChangeMessage(null, _junit, _user));
        }

        @Test
        public void testMoveNamesReadableFolder()
        {
            Container folder = ContainerManager.createContainer(_junit, FOLDER_NAME, _user);
            String message = getContainerChangeMessage(_junit.getId(), folder, _user);
            assertNotNull(message);
            assertEquals("Unexpected message", buildTag(CONTAINER_MESSAGE_TAG, "The user moved from the folder \"" + _junit.getPath() + "\" to the folder \"" + folder.getPath() + "\" since their last message."), message);
        }

        @Test
        public void testMoveHidesUnreadableFolder()
        {
            Container folder = ContainerManager.createContainer(_junit, FOLDER_NAME, _user);
            // A non-empty policy of its own, so the folder doesn't inherit the parent's
            MutableSecurityPolicy policy = new MutableSecurityPolicy(folder);
            policy.addRoleAssignment(_user, ReaderRole.class);
            SecurityPolicyManager.savePolicyForTests(policy, _user);
            User other = new User("labkey-assistant-other@example.com", Integer.MAX_VALUE - 2);
            assertFalse(folder.hasPermission(other, ReadPermission.class));

            String message = getContainerChangeMessage(folder.getId(), _junit, other);
            assertNotNull(message);
            assertEquals("Unexpected message", inaccessibleMoveMessage(), message);
            assertFalse(message, message.contains(folder.getPath()));
        }

        @Test
        public void testMoveFromDeletedFolder()
        {
            assertEquals("Unexpected message", inaccessibleMoveMessage(), getContainerChangeMessage(new GUID().toString(), _junit, _user));
        }

        private String inaccessibleMoveMessage()
        {
            return buildTag(CONTAINER_MESSAGE_TAG, "The user moved from a folder they can no longer access to the folder \"" + _junit.getPath() + "\" since their last message.");
        }

        @Test
        public void testReservedTagNamesIncludeContainerMessage()
        {
            assertEquals(Set.of("user_prompt", "labkey_resource", "current_context", "container_message"),
                    new LabKeyAssistantAgentAction().getReservedTagNames());
        }

        @Test
        public void testPromptFormatExplanationDescribesEveryReservedTag()
        {
            LabKeyAssistantAgentAction action = new LabKeyAssistantAgentAction();
            String explanation = action.getPromptFormatExplanation();
            for (String tag : action.getReservedTagNames())
                assertTrue(tag, explanation.contains("`<" + tag));
        }
    }
}
