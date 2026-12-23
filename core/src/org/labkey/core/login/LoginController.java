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

package org.labkey.core.login;

import jakarta.mail.Address;
import jakarta.mail.Message;
import jakarta.mail.MessagingException;
import jakarta.mail.internet.InternetAddress;
import jakarta.servlet.http.Cookie;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.apache.commons.lang3.StringUtils;
import org.apache.commons.lang3.Strings;
import org.apache.logging.log4j.Logger;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;
import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.labkey.api.action.ApiResponse;
import org.labkey.api.action.ApiSimpleResponse;
import org.labkey.api.action.ApiUsageException;
import org.labkey.api.action.FormHandlerAction;
import org.labkey.api.action.FormViewAction;
import org.labkey.api.action.MutatingApiAction;
import org.labkey.api.action.ReadOnlyApiAction;
import org.labkey.api.action.ReturnUrlForm;
import org.labkey.api.action.SimpleViewAction;
import org.labkey.api.action.SpringActionController;
import org.labkey.api.admin.AdminUrls;
import org.labkey.api.collections.LabKeyCollectors;
import org.labkey.api.collections.NamedObjectList;
import org.labkey.api.audit.AuditLogService;
import org.labkey.api.cache.Cache;
import org.labkey.api.cache.CacheManager;
import org.labkey.api.data.CompareType;
import org.labkey.api.data.Container;
import org.labkey.api.data.ContainerManager;
import org.labkey.api.data.CoreSchema;
import org.labkey.api.data.DbScope;
import org.labkey.api.data.Project;
import org.labkey.api.data.SimpleFilter;
import org.labkey.api.data.TableSelector;
import org.labkey.api.module.AllowedBeforeInitialUserIsSet;
import org.labkey.api.module.AllowedDuringUpgrade;
import org.labkey.api.module.IgnoresForbiddenProjectCheck;
import org.labkey.api.module.Module;
import org.labkey.api.module.ModuleHtmlView;
import org.labkey.api.module.ModuleLoader;
import org.labkey.api.query.FieldKey;
import org.labkey.api.security.ActionNames;
import org.labkey.api.security.AdminConsoleAction;
import org.labkey.api.security.AuthenticationConfiguration.LoginFormAuthenticationConfiguration;
import org.labkey.api.security.AuthenticationConfiguration.PrimaryAuthenticationConfiguration;
import org.labkey.api.security.AuthenticationConfiguration.SSOAuthenticationConfiguration;
import org.labkey.api.security.AuthenticationConfiguration.SecondaryAuthenticationConfiguration;
import org.labkey.api.security.AuthenticationConfigurationCache;
import org.labkey.api.security.AuthenticationManager;
import org.labkey.api.security.AuthenticationManager.AuthenticationResult;
import org.labkey.api.security.AuthenticationManager.AuthenticationStatus;
import org.labkey.api.security.AuthenticationManager.DisplayLocation;
import org.labkey.api.security.AuthenticationManager.LoginReturnProperties;
import org.labkey.api.security.AuthenticationManager.PendingPasswordChange;
import org.labkey.api.security.AuthenticationManager.PrimaryAuthenticationResult;
import org.labkey.api.security.AuthenticationProvider;
import org.labkey.api.security.AuthenticationProvider.SSOAuthenticationProvider;
import org.labkey.api.security.CSRF;
import org.labkey.api.security.DbLoginService;
import org.labkey.api.security.EntropyPasswordValidator;
import org.labkey.api.security.IgnoresTermsOfUse;
import org.labkey.api.security.LoginManager;
import org.labkey.api.security.LoginUrls;
import org.labkey.api.security.MutableSecurityPolicy;
import org.labkey.api.security.PasswordRule;
import org.labkey.api.security.RequiresLogin;
import org.labkey.api.security.RequiresNoPermission;
import org.labkey.api.security.RequiresPermission;
import org.labkey.api.security.SecurityManager;
import org.labkey.api.security.SecurityManager.UserManagementException;
import org.labkey.api.security.SecurityMessage;
import org.labkey.api.security.SecurityPolicyManager;
import org.labkey.api.security.User;
import org.labkey.api.security.UserManager;
import org.labkey.api.security.ValidEmail;
import org.labkey.api.security.ValidEmail.InvalidEmailException;
import org.labkey.api.security.WikiTermsOfUseProvider;
import org.labkey.api.security.WikiTermsOfUseProvider.TermsOfUseType;
import org.labkey.api.security.permissions.AbstractActionPermissionTest;
import org.labkey.api.security.permissions.AbstractContainerScopingTest;
import org.labkey.api.security.permissions.AdminOperationsPermission;
import org.labkey.api.security.permissions.TroubleshooterPermission;
import org.labkey.api.security.roles.SiteAdminRole;
import org.labkey.api.settings.AppProps;
import org.labkey.api.settings.LookAndFeelProperties;
import org.labkey.api.settings.WriteableLookAndFeelProperties;
import org.labkey.api.util.CSRFUtil;
import org.labkey.api.util.ConfigurationException;
import org.labkey.api.util.GUID;
import org.labkey.api.util.HelpTopic;
import org.labkey.api.util.HtmlString;
import org.labkey.api.util.EmailTransportProvider;
import org.labkey.api.util.MailHelper;
import org.labkey.api.util.PageFlowUtil;
import org.labkey.api.util.Pair;
import org.labkey.api.util.SimpleNamedObject;
import org.labkey.api.util.TestContext;
import org.labkey.api.util.URLHelper;
import org.labkey.api.util.logging.LogHelper;
import org.labkey.api.view.ActionURL;
import org.labkey.api.view.BadRequestException;
import org.labkey.api.view.ExternalRedirectException;
import org.labkey.api.view.HtmlView;
import org.labkey.api.view.HttpView;
import org.labkey.api.view.JspView;
import org.labkey.api.view.LabKeyKaptchaServlet;
import org.labkey.api.view.NavTree;
import org.labkey.api.view.NotFoundException;
import org.labkey.api.view.RedirectException;
import org.labkey.api.view.UnauthorizedException;
import org.labkey.api.view.UnsafeExternalRedirectException;
import org.labkey.api.view.VBox;
import org.labkey.api.view.ViewContext;
import org.labkey.api.view.WebPartView;
import org.labkey.api.view.template.PageConfig;
import org.labkey.api.wiki.WikiRendererType;
import org.labkey.api.wiki.WikiRenderingService;
import org.labkey.core.admin.AdminController;
import org.labkey.core.query.UserAuditProvider;
import org.labkey.core.security.PasswordExpiration;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.validation.BindException;
import org.springframework.validation.Errors;
import org.springframework.web.servlet.ModelAndView;
import org.springframework.web.servlet.mvc.Controller;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedList;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Supplier;

import static org.apache.commons.lang3.StringUtils.isNotBlank;
import static org.labkey.api.security.AuthenticationManager.ALLOW_GUEST_ACCESS_KEY;
import static org.labkey.api.security.AuthenticationManager.AUTO_CREATE_ACCOUNTS_KEY;
import static org.labkey.api.security.AuthenticationManager.AuthenticationStatus.Success;
import static org.labkey.api.security.AuthenticationManager.DEFAULT_DOMAIN;
import static org.labkey.api.security.AuthenticationManager.LOGIN_ATTEMPT_ENABLED_KEY;
import static org.labkey.api.security.AuthenticationManager.LOGIN_ATTEMPT_LIMIT_KEY;
import static org.labkey.api.security.AuthenticationManager.LOGIN_ATTEMPT_PERIOD_KEY;
import static org.labkey.api.security.AuthenticationManager.LOGIN_ATTEMPT_RESET_TIME_KEY;
import static org.labkey.api.security.AuthenticationManager.SELF_REGISTRATION_KEY;
import static org.labkey.api.security.AuthenticationManager.SELF_SERVICE_EMAIL_CHANGES_KEY;

public class LoginController extends SpringActionController
{
    private static final Logger _log = LogHelper.getLogger(LoginController.class, "User registration and authentication failures");
    private static final ActionResolver _actionResolver = new DefaultActionResolver(LoginController.class);

    public LoginController()
    {
        setActionResolver(_actionResolver);
    }

    @Override
    protected void beforeAction(Controller action)
    {
        ActionURL url = getViewContext().getActionURL();
        if (isNotBlank(url.getParameter("password")))
            throw new BadRequestException("password is not allowed on URL");
    }

    public static class LoginUrlsImpl implements LoginUrls
    {
        @Override
        public ActionURL getConfigureURL()
        {
            return new ActionURL(ConfigureAction.class, ContainerManager.getRoot());
        }

        @Override
        public ActionURL getInitialUserURL()
        {
            return new ActionURL(InitialUserAction.class, ContainerManager.getRoot());
        }

        @Override
        public ActionURL getVerificationURL(Container c, User user, String verification, @Nullable List<Pair<String, String>> extraParameters)
        {
            //FIX: 6021, use project container for this URL so it remains short but maintains the project look & feel settings
            ActionURL url = new ActionURL(SetPasswordAction.class, LookAndFeelProperties.getSettingsContainer(c));
            url.addParameter("verification", verification);

            if (null != extraParameters)
                url.addParameters(extraParameters);

            return url;
        }

        @Override
        public ActionURL getChangePasswordURL(Container c, @Nullable URLHelper returnUrl)
        {
            ActionURL url = new ActionURL(ChangePasswordAction.class, LookAndFeelProperties.getSettingsContainer(c));

            if (null != returnUrl)
                url.addReturnUrl(returnUrl);

            return url;
        }

        @Override
        public ActionURL getLoginURL()
        {
            return getLoginURL(HttpView.getContextContainer(), HttpView.getContextURLHelper());
        }

        @Override
        public ActionURL getLoginURL(URLHelper returnUrl)
        {
            // Use root as placeholder; extra path of returnUrl determines the real login URL path
            ActionURL url = new ActionURL(LoginAction.class, ContainerManager.getRoot());

            if (null == returnUrl)
                returnUrl = AppProps.getInstance().getHomePageActionURL();

            if (returnUrl instanceof ActionURL)
                url.setExtraPath(((ActionURL) returnUrl).getExtraPath());

            url.addReturnUrl(returnUrl);
            return url;
        }

        @Override
        public ActionURL getLoginURL(Container c, @Nullable URLHelper returnUrl)
        {
            ActionURL url = new ActionURL(LoginAction.class, c);

            if (null != returnUrl)
                url.addReturnUrl(returnUrl);

            return url;
        }

        @Override
        public ActionURL getForceReauthURL(Container c, boolean local, @Nullable URLHelper returnUrl)
        {
            ActionURL url = getLoginURL(c, returnUrl)
                .addParameter("forceReauth", true);

            // Customizes re-auth behavior for the local login page case (vs. CAS IdP case)
            if (local)
                url.addParameter("local", true);

            return url;
        }

        @Override
        public ActionURL getRegisterURL(Container c, @Nullable URLHelper returnUrl)
        {
            ActionURL url = new ActionURL(RegisterAction.class, c);

            if (null != returnUrl)
                url.addReturnUrl(returnUrl);

            return url;
        }

        @Override
        public ActionURL getLogoutURL(Container c)
        {
            return new ActionURL(LogoutAction.class, c);
        }

        @Override
        public ActionURL getLogoutURL(Container c, URLHelper returnUrl)
        {
            ActionURL url = getLogoutURL(c);
            url.addReturnUrl(returnUrl);
            return url;
        }

        @Override
        public ActionURL getStopImpersonatingURL(Container c, @Nullable URLHelper returnUrl)
        {
            ActionURL url = new ActionURL(StopImpersonatingAction.class, c);

            if (null != returnUrl)
                url.addReturnUrl(returnUrl);

            return url;
        }

        @Override
        public ActionURL getAgreeToTermsURL(Container c, URLHelper returnUrl)
        {
            ActionURL url = new ActionURL(AgreeToTermsAction.class, c);
            url.addReturnUrl(returnUrl);
            return url;
        }

        @Override
        public ActionURL getSSORedirectURL(SSOAuthenticationConfiguration<?> configuration, URLHelper returnUrl, boolean skipProfile)
        {
            ActionURL url = getRedirectURL(SsoRedirectAction.class, configuration, returnUrl);
            if (skipProfile)
            {
                url.addParameter("skipProfile", 1);
            }
            return url;
        }

        @Override
        public ActionURL getSSOReauthURL(SSOAuthenticationConfiguration<?> configuration, URLHelper returnUrl)
        {
            return getRedirectURL(SsoReauthAction.class, configuration, returnUrl);
        }

        private ActionURL getRedirectURL(Class<? extends Controller> redirectActionClass, SSOAuthenticationConfiguration<?> configuration, @Nullable URLHelper returnUrl)
        {
            ActionURL url = new ActionURL(redirectActionClass, ContainerManager.getRoot());
            url.addParameter("configuration", configuration.getRowId());
            if (null != returnUrl)
            {
                String fragment = returnUrl.getFragment();
                if (!returnUrl.isReadOnly())
                    returnUrl.setFragment(null);
                url.addReturnUrl(returnUrl);
                if (!StringUtils.isBlank(fragment))
                    url.replaceParameter("urlhash", "#" + fragment);
            }
            return url;
        }
    }

    private static boolean authenticate(LoginForm form, BindException errors, HttpServletRequest request)
    {
        if (request != null)
        {
            // 31000: fail login actions if parameters present on URL
            for (Pair<String, String> param : PageFlowUtil.fromQueryString(request.getQueryString()))
            {
                if ("email".equalsIgnoreCase(param.getKey()) || "password".equalsIgnoreCase(param.getKey()))
                {
                    errors.reject(ERROR_MSG, "Invalid request. email and/or password are not allowed on the URL.");
                    return false;
                }
            }
        }

        if (null == form.getEmail() || null == form.getPassword())
        {
            errors.reject(ERROR_MSG, "Please sign in using your email address and password.");
        }
        else
        {
            try
            {
                // Attempt authentication with all active form providers
                String formEmail = form.getEmail();
                PrimaryAuthenticationResult result = AuthenticationManager.authenticate(request, formEmail, form.getPassword(), form.getReturnUrlHelper(), true, form.isForceReauth());
                AuthenticationStatus status = result.getStatus();

                if (Success == status)
                {
                    AuthenticationManager.setPrimaryAuthenticationResult(request, result);
                    return true;   // Only success case... all other cases return false
                }
                else
                {
                    // Explicit test for valid email
                    ValidEmail email = SecurityManager.API_KEY.equals(formEmail) ? null : new ValidEmail(formEmail);

                    if (status.isPasswordChangeRequired())
                    {
                        // handleAuthentication() runs secondary authentication, then sends the user to change the password
                        AuthenticationManager.setPrimaryAuthenticationResult(request, result);
                    }
                    else
                    {
                        // Pass in normalized email address, but only if user provided a full email address
                        status.addUserErrorMessage(errors, result, formEmail.contains("@") ? email.getEmailAddress() : null, form.getReturnUrlHelper());
                    }
                }
            }
            catch (InvalidEmailException e)
            {
                String defaultDomain = ValidEmail.getDefaultDomain();
                StringBuilder sb = new StringBuilder();
                sb.append("Please sign in using your full email address, for example: ");
                if (!defaultDomain.isEmpty())
                {
                    sb.append("employee@");
                    sb.append(defaultDomain);
                    sb.append(" or ");
                }
                sb.append("employee@domain.com");
                errors.reject(ERROR_MSG, sb.toString());
            }
        }

        return false;
    }

    @SuppressWarnings("unused")
    @RequiresNoPermission
    @IgnoresTermsOfUse
    @IgnoresForbiddenProjectCheck
    public class RegisterAction extends SimpleViewAction<RegisterForm>
    {
        @Override
        public ModelAndView getView(RegisterForm form, BindException errors)
        {
            ModelAndView redirectView = redirectIfLoggedIn(form, false);
            if (redirectView != null) return redirectView;

            if (!AuthenticationManager.isRegistrationEnabled())
                throw new NotFoundException("Registration is not enabled.");
            PageConfig config = getPageConfig();
            config.setTitle("Register");
            config.setTemplate(PageConfig.Template.Dialog);
            config.setIncludeLoginLink(false);
            config.setIncludeSearch(false);

            JspView<?> jsp = new JspView<>("/org/labkey/core/login/register.jsp");

            WebPartView<?> view = ModuleHtmlView.get(ModuleLoader.getInstance().getCoreModule(), "register");
            view.setFrame(WebPartView.FrameType.NONE);
            jsp.setView("registerView", view);
            return jsp;
        }

        @Override
        public void addNavTrail(NavTree root)
        {
        }
    }

    @SuppressWarnings("unused")
    @RequiresNoPermission
    @IgnoresTermsOfUse
    public static class SuccessAction extends SimpleViewAction<Object>
    {
        @Override
        public ModelAndView getView(Object form, BindException errors)
        {
            PageConfig config = getPageConfig();
            config.setTitle("Success");
            config.setTemplate(PageConfig.Template.Dialog);
            config.setIncludeLoginLink(false);
            config.setIncludeSearch(false);
            return ModuleHtmlView.get(ModuleLoader.getInstance().getCoreModule(), "success");
        }

        @Override
        public void addNavTrail(NavTree root)
        {
        }
    }

    @SuppressWarnings("unused")
    @RequiresNoPermission
    @IgnoresTermsOfUse
    @AllowedDuringUpgrade
    @IgnoresForbiddenProjectCheck
    public static class RegisterUserAction extends MutatingApiAction<RegisterForm>
    {
        @Override
        public void validateForm(RegisterForm form, Errors errors)
        {
            if (StringUtils.isEmpty(form.getEmail()) || StringUtils.isEmpty(form.getEmailConfirmation()))
            {
                errors.reject(ERROR_REQUIRED, "You must verify your email address.");
            }
            else
            {
                try
                {
                    ValidEmail email = new ValidEmail(form.getEmail());
                    if (!form.getEmail().equals(form.getEmailConfirmation()))
                        errors.reject(ERROR_MSG, "The email addresses you have entered do not match. Please verify your email addresses below.");
                    else if (UserManager.userExists(email))
                    {
                        errors.reject(ERROR_MSG, "The email address you have entered is already associated with an account. If you have forgotten your password, you can <a href=\"login-resetPassword.view?\">reset your password</a>. Otherwise, please contact your administrator.");
                    }
                }
                catch (InvalidEmailException e)
                {
                    errors.reject(ERROR_MSG, "Your email address is not valid. Please verify your email address below.");
                }
            }

            String expectedKatpcha = LabKeyKaptchaServlet.consumeExpectedText(getViewContext().getRequestOrThrow().getSession(false));
            if (expectedKatpcha == null)
            {
                logger.info("Captcha not initialized for self-registration attempt");
                errors.reject(ERROR_MSG,"Captcha not initialized, please retry.");
            }
            else
            {
                if (!expectedKatpcha.equalsIgnoreCase(StringUtils.trimToNull(form.getKaptchaText())))
                {
                    logger.warn("Captcha text did not match for self-registration attempt for {}", form.getEmail());
                    errors.reject(ERROR_MSG,"Verification text does not match, please retry.");
                }
            }
        }

        @Override
        public Object execute(RegisterForm form, BindException errors) throws Exception
        {
            ApiSimpleResponse response = new ApiSimpleResponse();

            if (!AuthenticationManager.isRegistrationEnabled())
            {
                _log.warn("Attempt to register user using email {} with registration not enabled", form.getEmail());
                throw new NotFoundException("Registration is not enabled.");
            }

            ValidEmail email = new ValidEmail(form.getEmail());

            try
            {
                List<Pair<String, String>> extraParameters = form.getExtraParametersList();
                SecurityManager.addSelfRegisteredUser(getViewContext(), email, extraParameters, form.getProvider());
            }
            catch (ConfigurationException e)
            {
                errors.reject(ERROR_MSG, "There was a problem sending the registration email. Please contact your administrator.");
                _log.error("Error adding self registered user", e);
            }
            response.put("success", !errors.hasErrors());
            if (!errors.hasErrors())
                response.put("email", email.getEmailAddress());
            return response;
        }
    }

    public static class RegisterForm extends AbstractLoginForm
    {
        private String _email;
        private String _emailConfirmation;
        private boolean _isConfirmation;
        private String _kaptchaText;
        private String _provider = null;

        public void setEmail(String email)
        {
            _email = email;
        }

        public String getEmail()
        {
            return _email;
        }

        @SuppressWarnings("unused")
        public void setEmailConfirmation(String email)
        {
            _emailConfirmation = email;
        }

        public String getEmailConfirmation()
        {
            return _emailConfirmation;
        }

        public boolean isConfirmation()
        {
            return _isConfirmation;
        }

        @SuppressWarnings("unused")
        public void setIsConfirmation(boolean isConfirmation)
        {
            _isConfirmation = isConfirmation;
        }

        public String getKaptchaText()
        {
            return _kaptchaText;
        }

        @SuppressWarnings("unused")
        public void setKaptchaText(String kaptchaText)
        {
            _kaptchaText = kaptchaText;
        }

        public String getProvider()
        {
            return _provider;
        }

        @SuppressWarnings("unused")
        public void setProvider(String provider)
        {
            _provider = provider;
        }
    }

    /**
     * If user is already logged in, then redirect immediately. This handles users clicking on stale login links
     * (e.g., multiple tab scenario) but is also necessary because of Excel's link behavior (see #9246).
     * @return a view that will redirect the user if they're already logged in, or null if they're not logged in already
     */
    @Nullable
    private ModelAndView redirectIfLoggedIn(AbstractLoginForm form, boolean forceLogin)
    {
        if (getUser().isGuest() || forceLogin)
        {
            return null;
        }

        URLHelper returnUrl = form.getReturnUrlHelper();

        // Create LoginReturnProperties if we have a returnUrl or skipProfile param
        LoginReturnProperties properties = null != returnUrl || form.getSkipProfile()
                ? new LoginReturnProperties(returnUrl, form.getUrlhash(), form.getSkipProfile()) : null;

        throw new ExternalRedirectException(AuthenticationManager.getAfterLoginURL(getContainer(), properties, getUser()));
    }

    @RequiresNoPermission
    @ActionNames("login, showLogin")
    @IgnoresTermsOfUse
    @IgnoresForbiddenProjectCheck
    @AllowedDuringUpgrade
    public class LoginAction extends SimpleViewAction<LoginForm>
    {
        @Override
        public ModelAndView getView(LoginForm form, BindException errors)
        {
            var canonicalUrl = PageFlowUtil.urlProvider(LoginUrls.class).getLoginURL(ContainerManager.getRoot(), null);
            getPageConfig().setCanonicalLink(canonicalUrl.getURIString());

            ModelAndView redirectView = redirectIfLoggedIn(form, form.isForceReauth());
            if (redirectView != null) return redirectView;

            HttpServletRequest request = getViewContext().getRequest();

            // Clear authentication state. If, for example, user hits back button in the midst of two-factor auth workflow
            // then start all over with the authentication process. Preserve other session attributes (e.g., login return
            // properties, terms of use acceptance, etc.)
            // GH Issue 1829: an image or fetch redirected here (e.g., a page's unreadable images) isn't the user starting over
            String fetchMode = request.getHeader("Sec-Fetch-Mode");
            if (null == fetchMode || "navigate".equals(fetchMode))
                AuthenticationManager.clearAuthenticationProcessAttributes(request);

            return showLogin(form, errors, request, getPageConfig());
        }

        @Override
        public void addNavTrail(NavTree root)
        {
        }
    }

    @SuppressWarnings("unused")
    @RequiresNoPermission
    @IgnoresTermsOfUse
    @IgnoresForbiddenProjectCheck
    @AllowedDuringUpgrade
    @CSRF(CSRF.Method.NONE) // don't need CSRF for actions that require a password
    public class LoginApiAction extends MutatingApiAction<LoginForm>
    {
        @Override
        public Object execute(LoginForm form, BindException errors)
        {
            HttpServletRequest request = getViewContext().getRequestOrThrow();

            // Store passed in returnUrl and skipProfile param at the start of the login so we can redirect to it after
            // any password resets, secondary logins, profile updates, etc. have finished
            URLHelper returnUrl = form.getReturnUrlHelper();
            if (null != returnUrl || form.getSkipProfile())
            {
                LoginReturnProperties properties = new LoginReturnProperties(returnUrl, form.getUrlhash(), form.getSkipProfile());
                AuthenticationManager.setLoginReturnProperties(request, properties);
            }

            // TODO: check during upgrade?
            Project termsProject = getTermsOfUseProject(form);
            boolean isGuest = getUser().isGuest();

            if (!form.isForceReauth() && !isTermsOfUseApproved(form) && AppProps.getInstance().getTermsOfUseFrequencySeconds() == 0)
            {
                if (null != termsProject)
                {
                    // Adjust message for guest vs. already logged in
                    errors.rejectValue("approvedTermsOfUse", ERROR_MSG, "To use the " + termsProject.getName() + " project, you must " + (isGuest ? "log in and " : "") + "approve the terms of use.");
                }
                else
                {
                    errors.rejectValue("approvedTermsOfUse", ERROR_MSG, "To use this site, you must check the box to approve the terms of use.");
                }
                return false;
            }

            ApiSimpleResponse response = null;
            boolean success = authenticate(form, errors, request);

            // TODO: Handle errors? Handle setPassword? SSO? Update profile?

            if (success)
            {
                // Don't touch the session in the re-auth case (e.g., CAS renew=true). The CAS spec is silent on
                // expected behavior when no "ticket-signing ticket" (session, in our case) exists and a "renew" is
                // requested, but this seems consistent with "ignore the current session" when renew is requested.
                // Stash the reauth context in session so handleAuthentication can issue the reauth token after
                // primary authentication succeeds without running the full login completion flow.
                if (form.isForceReauth())
                    AuthenticationManager.setReauthFlow(request, form.isLocal());

                AuthenticationResult authResult = AuthenticationManager.handleAuthentication(request, getContainer(), !form.isForceReauth());
                // getUser will return null if authentication is incomplete as is the case when secondary authentication is required
                User user = authResult.getUser();
                URLHelper redirectUrl = authResult.getRedirectURL();
                response = new ApiSimpleResponse();
                response.put("success", true);

                if (!form.isForceReauth() && form.isApprovedTermsOfUse())
                {
                    // Pass in the user to setTermsOfUseApproved(), since the ViewContext doesn't have the authenticated
                    // user yet. Also, if MFA is configured, authResult user will be null; pull user from primary
                    // result in that case.
                    User acceptingUser = user;
                    if (null == acceptingUser)
                    {
                        PrimaryAuthenticationResult primaryResult = AuthenticationManager.getPrimaryAuthenticationResult(request.getSession(true));
                        if (primaryResult != null)
                            acceptingUser = primaryResult.getUser();
                    }

                    if (form.getTermsOfUseType() == TermsOfUseType.PROJECT_LEVEL)
                        WikiTermsOfUseProvider.setTermsOfUseApproved(getViewContext(), WikiTermsOfUseProvider.getTermsContainer(termsProject), acceptingUser);
                    else if (form.getTermsOfUseType() == TermsOfUseType.SITE_WIDE)
                        WikiTermsOfUseProvider.setTermsOfUseApproved(getViewContext(), ContainerManager.getRoot(), acceptingUser);
                    response.put("approvedTermsOfUse", true);
                }

                // Use the full hostname in the URL if we have one, otherwise just go with a local URI
                String redirectString = redirectUrl.getHost() != null && redirectUrl.getScheme() != null ? redirectUrl.getURIString() : redirectUrl.toString();

                if (null != user)
                {
                    response.put("user", User.getUserProps(user, getContainer()));
                    if (!StringUtils.isEmpty(redirectUrl.getURIString()))
                        response.put(ActionURL.Param.returnUrl.name(), redirectString);
                    else
                        response.put(ActionURL.Param.returnUrl.name(), StringUtils.defaultIfEmpty(form.getReturnUrl(),  AppProps.getInstance().getHomePageActionURL().getPath()));
                }
                else
                {
                    // AuthenticationResult indicated that a secondary authentication is needed. Inform js handler to
                    // load page from secondary authenticator url
                    response.put(ActionURL.Param.returnUrl.name(), redirectString);
                }
            }
            else if (!errors.hasErrors())
            {
                // No errors means the password is correct but expired or too weak: send the client to secondary authentication or the change password page
                AuthenticationResult authResult = AuthenticationManager.handleAuthentication(getViewContext().getRequest(), getContainer());
                if (null != authResult.getRedirectURL() && !authResult.getRedirectURL().getPath().isEmpty())
                {
                    URLHelper redirectUrl = authResult.getRedirectURL();

                    // Use the full hostname in the URL if we have one, otherwise just go with a local URI
                    String redirectString = redirectUrl.getHost() != null && redirectUrl.getScheme() != null ? redirectUrl.getURIString() : redirectUrl.toString();

                    response = new ApiSimpleResponse();
                    response.put("success", false);
                    response.put(ActionURL.Param.returnUrl.name(), redirectString);
                    PendingPasswordChange pending = AuthenticationManager.getPendingPasswordChange(request);
                    if (null != pending)
                        response.put("message", pending.message());
                }
            }

            /* add CSRF token here, might help some callers avoid second call to whoami.api */
            if (null != response)
                response.put("CSRF", CSRFUtil.getExpectedToken(getViewContext()));
            return response;
        }
    }

    @SuppressWarnings("unused")
    @RequiresNoPermission
    @IgnoresTermsOfUse
    @AllowedDuringUpgrade
    @IgnoresForbiddenProjectCheck
    public static class GetPasswordRulesInfoAction extends ReadOnlyApiAction<Object>
    {
        @Override
        public Object execute(Object o, BindException errors)
        {
            ApiSimpleResponse response = new ApiSimpleResponse();
            PasswordRule passwordRule = DbLoginService.get().getPasswordRule();

            response.put("full", passwordRule.getFullRuleHtml().toString());
            response.put("summary", passwordRule.getSummaryRuleHtml().toString());
            response.put("shouldShowPasswordGuidance", passwordRule.shouldShowPasswordGuidance());
            return response;
        }
    }

    @SuppressWarnings("unused")
    @RequiresNoPermission
    @IgnoresTermsOfUse
    @AllowedDuringUpgrade
    @IgnoresForbiddenProjectCheck
    public class ChangePasswordApiAction extends MutatingApiAction<SetPasswordForm>
    {
        protected User _user = null;
        private PendingPasswordChange _pending = null;

        @Override
        public void validateForm(SetPasswordForm form, Errors errors)
        {
            _pending = AuthenticationManager.getPendingPasswordChange(getViewContext().getRequestOrThrow());
            User user = getChangePasswordUser(_pending);
            if (!validateChangePassword(user, errors))
                _user = user;
        }

        @Override
        public Object execute(SetPasswordForm form, BindException errors) throws Exception
        {
            ApiSimpleResponse response = new ApiSimpleResponse();
            HttpServletRequest request = getViewContext().getRequest();
            String oldPassword = request.getParameter("oldPassword");

            if (null != _pending || isOldPasswordMatch(_user, oldPassword, errors))
            {
                AuthenticationResult result = attemptSetPassword(_user, form.getReturnUrlHelper(), "Changed password.", false, errors);
                if (result != null)
                    response.put(ActionURL.Param.returnUrl.name(), result.getRedirectURL());
            }

            response.put("success", !errors.hasErrors());
            if (errors.hasErrors())
                response.put("message", errors.getMessage());
            return response;
        }
    }

    @SuppressWarnings("unused")
    @RequiresNoPermission
    @IgnoresTermsOfUse
    @AllowedDuringUpgrade
    @IgnoresForbiddenProjectCheck
    public class SetPasswordApiAction extends MutatingApiAction<SetPasswordForm>
    {
        @Override
        public Object execute(SetPasswordForm form, BindException errors) throws Exception
        {
            ApiSimpleResponse response = new ApiSimpleResponse();

            if (!errors.hasErrors())
            {
                User user = attemptVerification(form, errors);
                if (user != null)
                {
                    AuthenticationResult result = attemptSetPassword(user, form.getReturnUrlHelper(), "Verified and chose a password.", true, errors);
                    if (result != null)
                        response.put(ActionURL.Param.returnUrl.name(), result.getRedirectURL());
                }
            }

            response.put("success", !errors.hasErrors());
            if (errors.hasErrors())
                response.put("message", errors.getMessage());

            return response;
        }
    }

    @SuppressWarnings("unused")
    @RequiresNoPermission
    @IgnoresTermsOfUse
    @AllowedDuringUpgrade
    @IgnoresForbiddenProjectCheck
    public class ResetPasswordApiAction extends MutatingApiAction<LoginForm>
    {
        @Override
        public Object execute(LoginForm form, BindException errors)
        {
            final ApiSimpleResponse response = new ApiSimpleResponse();

            Pair<Boolean, String> pair = attemptPasswordReset(form.getEmail(), form.getProvider());
            response.put("success", pair.first);
            response.put("message", pair.second);

            return response;
        }
    }

    private Pair<Boolean, String> attemptPasswordReset(String rawEmail, String providerName)
    {
        if (null == rawEmail)
        {
            return Pair.of(false, "You must enter an email address.");
        }

        ValidEmail email;

        try
        {
            email = new ValidEmail(rawEmail);
        }
        catch (InvalidEmailException e)
        {
            return Pair.of(false, "Reset Password failed: " + rawEmail + " is not a valid email address.");
        }

        // Every case below this point should result in the same, generic message being displayed to the user to avoid revealing any details about accounts, #33907

        String address = String.valueOf(getViewContext().getRequestOrThrow().getRemoteAddr());
        if (isOverResetLimit(RESET_REQUESTS_BY_ADDRESS, address, MAX_RESET_REQUESTS_PER_ADDRESS))
        {
            _log.warn("Password reset for {} from {} not sent: too many reset requests from the address", email, address);
            return resetPasswordResponse(null, null, null);
        }

        final User user = UserManager.getUser(email);

        if (null == user)
        {
            _log.warn("Password reset attempted for an email that doesn't match an existing account: {}", email);
            return resetPasswordResponse(user, null, null);
        }

        // Counted only for requests that email the account; each new link replaces the last, so the holder's newest email still works
        if (isOverResetLimit(RESET_REQUESTS_BY_ACCOUNT, email.getEmailAddress(), MAX_RESET_REQUESTS_PER_ACCOUNT))
        {
            _log.warn("Password reset for {} from {} not sent: too many reset requests for the account", email, address);
            return resetPasswordResponse(null, null, null);
        }

        if (!LoginManager.loginExists(user))
        {
            _log.warn("Password reset attempted for an account that doesn't have a password: {}", email);
            return resetPasswordResponse(user, "You cannot reset the password for your account because it doesn't have a password. This usually means you log in via LDAP or single sign-on. Contact a server administrator if you have questions.", "Reset Password failed: " + email + " does not have a password");
        }

        if (!user.isActive())
        {
            return resetPasswordResponse(user, "You cannot reset your password because your account has been deactivated. Contact a server administrator if you have questions.", email + " attempted to reset the password for an inactive account" );
        }

        try
        {
            // Create a verification key to email the user
            String verification = LoginManager.createVerification(user, LoginManager.RESET_LINK_TIMEOUT);
            try
            {
                Container c = getContainer();
                LookAndFeelProperties laf = LookAndFeelProperties.getInstance(c);
                final SecurityMessage message = SecurityManager.getResetMessage(false, user, providerName);
                ActionURL verificationURL = LoginManager.createModuleVerificationURL(c, user, verification, null, providerName, false);

                final User system = new User(laf.getSystemEmailAddress(), 0);
                system.setFirstName(laf.getCompanyName());
                SecurityManager.sendEmail(c, system, message, email.getEmailAddress(), verificationURL, LoginManager.RESET_LINK_TIMEOUT);

                // TODO: When is this ever true? Admin reset goes through a different code path!
                if (!user.getEmail().equals(email.getEmailAddress()))
                {
                    final SecurityMessage adminMessage = SecurityManager.getResetMessage(true, user, providerName);
                    message.setTo(email.getEmailAddress());
                    SecurityManager.sendEmail(c, user, adminMessage, user.getEmail(), verificationURL, LoginManager.RESET_LINK_TIMEOUT);
                }
            }
            catch (ConfigurationException | MessagingException e)
            {
                _log.error("Password reset email could not be sent", e);
                return resetPasswordResponse(user, "Your reset password email could not be sent due to a server configuration problem. Contact a server administrator.", email + " reset the password, but sending the email failed");
            }
        }
        catch (UserManagementException e)
        {
            _log.error("Password reset failed", e);
            return resetPasswordResponse(user, null, email + " attempted to reset the password, but the reset failed: " + e.getMessage());
        }

        return resetPasswordResponse(user, null, null);
    }

    // A counter expires a full window after its first request, so each key gets at most the max per window
    private static final long RESET_REQUEST_WINDOW = TimeUnit.HOURS.toMillis(1);
    private static final int MAX_RESET_REQUESTS_PER_ACCOUNT = 3;
    private static final int MAX_RESET_REQUESTS_PER_ADDRESS = 20;
    private static final Cache<String, AtomicInteger> RESET_REQUESTS_BY_ACCOUNT = CacheManager.getCache(String.class, 10_000, RESET_REQUEST_WINDOW, "Password reset requests by account");
    private static final Cache<String, AtomicInteger> RESET_REQUESTS_BY_ADDRESS = CacheManager.getCache(String.class, 10_000, RESET_REQUEST_WINDOW, "Password reset requests by address");

    private static boolean isOverResetLimit(Cache<String, AtomicInteger> requests, String key, int max)
    {
        return requests.get(key, null, (_, _) -> new AtomicInteger()).incrementAndGet() > max;
    }

    // Generic message that we display to users for most success and failure situations, to avoid revealing whether an account exists or not, #33907
    private static final String GENERIC_RESET_PASSWORD_MESSAGE = "Password reset was attempted. If an active account with this email address exists on the server, you will receive an email message with password reset instructions.";

    private Pair<Boolean, String> resetPasswordResponse(User user, @Nullable String failureEmailMessage, @Nullable String failureLogMessage)
    {
        if (null != failureEmailMessage)
        {
            try
            {
                Container c = getContainer();
                LookAndFeelProperties laf = LookAndFeelProperties.getInstance(c);
                Message msg = MailHelper.createMessage(laf.getSystemEmailAddress(), user.getEmail());
                msg.setSubject(laf.getShortName() + " Password Reset Attempt Failed");
                msg.setText(failureEmailMessage + "\n\nThe " + laf.getCompanyName() + " " + laf.getShortName() + " home page is " + ActionURL.getBaseServerURLWithContextPath() + ".");
                MailHelper.send(msg, user, c);
            }
            catch (MessagingException e)
            {
                _log.error("Error sending failure message email to password reset user", e);
            }
        }

        if (null != failureLogMessage)
        {
            UserManager.addToUserHistory(user, failureLogMessage);
        }

        return Pair.of(true, GENERIC_RESET_PASSWORD_MESSAGE);
    }

    @SuppressWarnings("unused")
    @RequiresNoPermission
    @IgnoresTermsOfUse
    @AllowedDuringUpgrade
    @IgnoresForbiddenProjectCheck
    public class AcceptTermsOfUseApiAction extends MutatingApiAction<AgreeToTermsForm>
    {
        @Override
        public Object execute(AgreeToTermsForm form, BindException errors)
        {
            Project project = getTermsOfUseProject(form);
            if (!form.isApprovedTermsOfUse())
            {
                if (null != project)
                {
                    errors.reject(ERROR_MSG, "To use the " + project.getName() + " project, you must check the box to approve the terms of use.");
                }
                else
                {
                    errors.reject(ERROR_MSG, "To use this site, you must check the box to approve the terms of use.");
                }
                return false;
            }
            if (form.getTermsOfUseType() == TermsOfUseType.PROJECT_LEVEL)
                WikiTermsOfUseProvider.setTermsOfUseApproved(getViewContext(), WikiTermsOfUseProvider.getTermsContainer(project));
            else if (form.getTermsOfUseType() == TermsOfUseType.SITE_WIDE)
                WikiTermsOfUseProvider.setTermsOfUseApproved(getViewContext(), ContainerManager.getRoot());
            else
            {
                errors.reject(ERROR_MSG, "Unable to determine the terms of use type from the information submitted on the form.");
            }
            ApiSimpleResponse response = new ApiSimpleResponse();
            response.put("success", true);
            return response;
        }
    }

    @SuppressWarnings("unused")
    @RequiresNoPermission
    @IgnoresTermsOfUse
    @AllowedDuringUpgrade
    @IgnoresForbiddenProjectCheck
    public class GetTermsOfUseApiAction extends MutatingApiAction<AgreeToTermsForm>
    {
        @Override
        public Object execute(AgreeToTermsForm form, BindException errors)
        {
            ApiSimpleResponse response = new ApiSimpleResponse();
            WikiTermsOfUseProvider.TermsOfUse tou = WikiTermsOfUseProvider.getTermsOfUse(getTermsOfUseProject(form));
            response.put("termsOfUseContent", HtmlString.toString(tou.getHtml()));
            response.put("termsOfUseType", tou.getType());
            return response;
        }
    }

    @SuppressWarnings("unused")
    @RequiresNoPermission
    @IgnoresTermsOfUse
    @AllowedDuringUpgrade
    @IgnoresForbiddenProjectCheck
    public static class GetLoginMechanismsApiAction extends MutatingApiAction<LoginForm>
    {
        @Override
        public Object execute(LoginForm form, BindException errors)
        {
            ApiSimpleResponse response = new ApiSimpleResponse();
            URLHelper returnUrl = form.getReturnUrlHelper();
            if (null != returnUrl && null != form.getUrlhash())
            {
                returnUrl.setFragment(form.getUrlhash().replace("#", ""));
            }
            HtmlString otherLoginMechanisms = AuthenticationManager.getLoginPageLogoHtml(returnUrl);
            response.put("otherLoginMechanismsContent", null != otherLoginMechanisms ? otherLoginMechanisms.toString() : null);
            return response;
        }
    }

    @SuppressWarnings("unused")
    @RequiresNoPermission
    @IgnoresTermsOfUse
    @AllowedDuringUpgrade
    @IgnoresForbiddenProjectCheck
    public static class GetRegistrationConfigApiAction extends ReadOnlyApiAction<Object>
    {
        @Override
        public Object execute(Object o, BindException errors)
        {
            ApiSimpleResponse response = new ApiSimpleResponse();
            response.put("enabled", AuthenticationManager.isRegistrationEnabled());
            return response;
        }
    }


    @SuppressWarnings("unused")
    @RequiresNoPermission
    @IgnoresTermsOfUse
    @IgnoresForbiddenProjectCheck
    // @AllowedDuringUpgrade
    public static class IsAgreeOnlyApiAction extends MutatingApiAction<AgreeToTermsForm>
    {
        @Override
        public Object execute(AgreeToTermsForm form, BindException errors)
        {
            ApiSimpleResponse response = new ApiSimpleResponse();
            boolean isGuest = getUser().isGuest();
            if (!isGuest) {
                response.put("isAgreeOnly", true);
            }
            return response;
        }
    }

    private HttpView<?> showLogin(LoginForm form, BindException errors, HttpServletRequest request, PageConfig page)
    {
        String email = form.getEmail();

        // If email is null, check to see if email is saved in cookie
        // If email is already filled in (e.g., from setPassword), use it instead of the cookie

        if (null == email)
        {
            email = getEmailFromCookie(request);
            form.setEmail(email);
        }

        VBox vBox = new VBox();

        if (ModuleLoader.getInstance().isUpgradeRequired() || ModuleLoader.getInstance().isUpgradeInProgress())
        {
            HtmlView updateMessageView = new HtmlView("Server upgrade in progress", HtmlString.unsafe(
                    "This server is being upgraded to a new version of LabKey Server.<br/>" +
                    "Only Site Administrators are permitted to log in during the upgrade process."));
            vBox.addView(updateMessageView);
        }
        else if (!ModuleLoader.getInstance().isStartupComplete())
        {
            HtmlView startupMessageView = new HtmlView("Server startup in progress", HtmlString.unsafe(
                    "This server is starting up.<br/>" +
                    "Only Site Administrators are permitted to log in during the startup process."));
            vBox.addView(startupMessageView);
        }
        else if (isAdminOnlyMode())
        {
            WikiRenderingService wikiService = WikiRenderingService.get();
            HtmlString content = wikiService.getFormattedHtml(WikiRendererType.RADEOX, ModuleLoader.getInstance().getAdminOnlyMessage(), "Admin only message");
            HtmlView adminMessageView = new HtmlView("The site is currently undergoing maintenance", content);
            vBox.addView(adminMessageView);
        }
        else if (request.getParameter("_skipAutoRedirect") == null)
        {
            // see if any of the SSO auth providers are set to autoRedirect from the login action
            SSOAuthenticationConfiguration<?> ssoAuthenticationConfiguration = AuthenticationManager.getAutoRedirectSSOAuthConfiguration();
            if (ssoAuthenticationConfiguration != null)
                return HttpView.redirect(ssoAuthenticationConfiguration.getLinkFactory().getURL(form.getReturnUrlHelper(), form.getSkipProfile()));
        }

        page.setTemplate(PageConfig.Template.Dialog);
        page.setIncludeLoginLink(false);
        page.setIncludeSearch(false);
        page.setTitle("Sign In");

        vBox.addView(getLoginView(errors));

        return vBox;
    }

    private WebPartView<?> getLoginView(BindException errors)
    {
        // Get the login page specified by controller-action in the Look and Feel Settings
        // This is placed in showLogin() instead of the getLoginURL() to ensure that the logic above
        // regarding 'server upgrade' and 'server startup' is executed regardless of the custom login action the user specified.
        String loginController = "login";
        String loginAction = "login";
        String customLogin = StringUtils.trimToNull(LookAndFeelProperties.getInstance(getContainer()).getCustomLogin());
        WebPartView<?> view = null;
        if (null != customLogin)
        {
            ActionURL url = new ActionURL(customLogin);
            String customLoginAction = url.getAction();
            String customLoginController =  url.getController();
            if (null != customLoginController && !customLoginController.isEmpty() && null != customLoginAction && !customLoginAction.isEmpty())
            {
                loginController = customLoginController;
                loginAction = customLoginAction;
            }
        }
        if (!loginController.equals("login") || !loginAction.equals("login"))
        {
            Module loginModule = ModuleLoader.getInstance().getModule(loginController);
            // custom login
            if (null != loginModule)
                view = ModuleHtmlView.get(loginModule, loginAction);
            if (null == view )
            {
                // custom failed so default to login-login html with error message
                errors.reject(ERROR_MSG, "Custom login page specified via Look and Feel Settings as: '" + customLogin + "' was not found. Default login page being used instead.");
                view = ModuleHtmlView.get(ModuleLoader.getInstance().getCoreModule(), "login");
            }
        }
        else
        {
            // the login.html is in the core/resources/views
            view = ModuleHtmlView.get(ModuleLoader.getInstance().getCoreModule(), loginAction);
        }
        if (null != view)
        {
            view.setFrame(WebPartView.FrameType.NONE);
        }
        else
        {
            // Neither the default login page at core/resources/views/login.html or the custom login described in admin console were found
            throw new NotFoundException("Neither the custom login page specified via Look and Feel Settings as: " + customLogin + " or the default login page were found.");
        }
        return view;
    }

    public boolean isAdminOnlyMode()
    {
        return AppProps.getInstance().isUserRequestedAdminOnlyMode() || (ModuleLoader.getInstance().isUpgradeRequired() && UserManager.hasUsers());
    }

    @Nullable
    public static String getEmailFromCookie(HttpServletRequest request)
    {
        String email = null;
        Cookie[] cookies = request.getCookies();

        if (null != cookies)
        {
            // Starting in LabKey 9.1, the cookie value is URL encoded to allow for special characters like @. See #6736.
            String encodedEmail = PageFlowUtil.getCookieValue(cookies, "email", null);

            try
            {
                if (null != encodedEmail)
                    email = PageFlowUtil.decode(encodedEmail);
            }
            catch (IllegalArgumentException e)
            {
                // If it's not properly encoded, ignore it
            }
        }

        return email;
    }

    @RequiresNoPermission
    @IgnoresTermsOfUse
    public class AgreeToTermsAction extends FormViewAction<AgreeToTermsForm>
    {
        @Override
        public void validateCommand(AgreeToTermsForm form, Errors errors)
        {
        }

        @Override
        public ModelAndView getView(AgreeToTermsForm form, boolean reshow, BindException errors)
        {
            // Consider: replace with a getCustomAgreeToTermsView() that reads a custom agreeToTerms.html file
            AgreeToTermsView view = new AgreeToTermsView(form, errors);

            PageConfig page = getPageConfig();

            page.setTemplate(PageConfig.Template.Dialog);
            page.setTitle("Terms Of Use");
            page.setIncludeLoginLink(false);
            page.setIncludeSearch(false);

            return view;
        }

        @Override
        public boolean handlePost(AgreeToTermsForm form, BindException errors)
        {
            Project project = getTermsOfUseProject(form);

            if (!form.isApprovedTermsOfUse())
            {
                if (null != project)
                {
                    errors.reject(ERROR_MSG, "To use the " + project.getName() + " project, you must check the box to approve the terms of use.");
                }
                else
                {
                    errors.reject(ERROR_MSG, "To use this site, you must check the box to approve the terms of use.");
                }
                return false;
            }

            if (form.getTermsOfUseType() == TermsOfUseType.PROJECT_LEVEL)
                WikiTermsOfUseProvider.setTermsOfUseApproved(getViewContext(), WikiTermsOfUseProvider.getTermsContainer(project));
            else if (form.getTermsOfUseType() == TermsOfUseType.SITE_WIDE)
                WikiTermsOfUseProvider.setTermsOfUseApproved(getViewContext(), ContainerManager.getRoot());

            return true;
        }

        @Override
        public URLHelper getSuccessURL(AgreeToTermsForm form)
        {
            return form.getReturnUrlHelper();
        }

        @Override
        public void addNavTrail(NavTree root)
        {
        }
    }

    private class AgreeToTermsView extends JspView<AgreeToTermsBean>
    {
        private AgreeToTermsView(AgreeToTermsForm form, BindException errors)
        {
            super("/org/labkey/core/login/termsOfUse.jsp", new AgreeToTermsBean(form), errors);
            setFrame(FrameType.NONE);
        }
    }

    public class AgreeToTermsBean
    {
        public final AgreeToTermsForm form;
        public HtmlString termsOfUseHTML = null;

        private AgreeToTermsBean(AgreeToTermsForm form)
        {
            this.form = form;

            try
            {
                Project project = getTermsOfUseProject(form);

                // Display the terms of use if this is the terms-of-use page or user hasn't already approved them. #4684
                WikiTermsOfUseProvider.TermsOfUse terms = WikiTermsOfUseProvider.getTermsOfUse(project);
                if (terms.getType() != TermsOfUseType.NONE)
                {
                    this.form.setTermsOfUseType(terms.getType());
                    termsOfUseHTML = terms.getHtml();
                }
            }
            catch (Exception e)
            {
                throw new RuntimeException(e);
            }
        }
    }

    @Nullable
    private Project getTermsOfUseProject(AgreeToTermsForm form)
    {
        if (null != form.getTermsOfUseType() && (form.getTermsOfUseType() == TermsOfUseType.SITE_WIDE))
            return null;
        else
            return PageFlowUtil.getTermsOfUseProject(getContainer(), form.getReturnUrl());
    }

    private boolean isTermsOfUseApproved(AgreeToTermsForm form)
    {
        Project termsProject = getTermsOfUseProject(form);
        return form.isApprovedTermsOfUse() || !WikiTermsOfUseProvider.isTermsOfUseRequired(getViewContext(), termsProject);
    }

    private static abstract class AbstractLoginForm extends ReturnUrlForm
    {
        private boolean _skipProfile = false;

        public boolean getSkipProfile()
        {
            return _skipProfile;
        }

        @SuppressWarnings({"UnusedDeclaration"})
        public void setSkipProfile(boolean skipProfile)
        {
            _skipProfile = skipProfile;
        }

        public List<Pair<String, String>> getExtraParametersList()
        {
            List<Pair<String, String>> extraParams = new ArrayList<>();
            if (getSkipProfile())
                extraParams.add(new Pair<>("skipProfile", "1"));

            if (null != getReturnUrl())
                extraParams.add(new Pair<>(ActionURL.Param.returnUrl.name(), getReturnUrl()));

            return extraParams;
        }
    }

    public static class AgreeToTermsForm extends AbstractLoginForm
    {
        private boolean approvedTermsOfUse;
        private TermsOfUseType termsOfUseType;

        public void setTermsOfUseType(TermsOfUseType type) { this.termsOfUseType = type; }

        public TermsOfUseType getTermsOfUseType() { return this.termsOfUseType; }

        public boolean isApprovedTermsOfUse()
        {
            return approvedTermsOfUse;
        }

        @SuppressWarnings({"UnusedDeclaration"})
        public void setApprovedTermsOfUse(boolean approvedTermsOfUse)
        {
            this.approvedTermsOfUse = approvedTermsOfUse;
        }
    }

    public static class LoginForm extends AgreeToTermsForm
    {
        private String email;
        private String password;
        private String provider;
        private boolean forceReauth = false;     // If true, require valid credentials even if logged in
        private boolean local = false;           // If true, require on re-auth that current session user matches re-auth user

        public String getProvider()
        {
            return this.provider;
        }

        @SuppressWarnings({"UnusedDeclaration"})
        public void setProvider(String provider)
        {
            this.provider = provider;
        }

        public String getEmail()
        {
            return this.email;
        }

        @SuppressWarnings({"UnusedDeclaration"})
        public void setEmail(String email)
        {
            this.email = email;
        }

        public String getPassword()
        {
            return password;
        }

        @SuppressWarnings({"UnusedDeclaration"})
        public void setPassword(String password)
        {
            this.password = password;
        }

        public boolean isForceReauth()
        {
            return forceReauth;
        }

        @SuppressWarnings("unused")
        public void setForceReauth(boolean forceReauth)
        {
            this.forceReauth = forceReauth;
        }

        public boolean isLocal()
        {
            return local;
        }

        @SuppressWarnings("unused")
        public void setLocal(boolean local)
        {
            this.local = local;
        }
    }

    @RequiresNoPermission
    @IgnoresTermsOfUse
    @AllowedDuringUpgrade
    @IgnoresForbiddenProjectCheck
    public static class LogoutAction extends FormHandlerAction<ReturnUrlForm>
    {
        private URLHelper _redirectURL = null;

        @Override
        public void validateCommand(ReturnUrlForm target, Errors errors)
        {
        }

        @Override
        public boolean handlePost(ReturnUrlForm form, BindException errors) throws Exception
        {
            _redirectURL = SecurityManager.logoutUser(getViewContext().getRequest(), getUser(), form.getReturnUrlHelper(AppProps.getInstance().getHomePageActionURL()));
            return true;
        }

        @Override
        public URLHelper getSuccessURL(ReturnUrlForm form)
        {
            if (null != _redirectURL)
            {
                // It's safe to bypass checking the external redirect allow list in this case because we are redirecting
                // to the administrator-provided URL from the SSO authentication configuration (e.g., CAS logout).
                throw new UnsafeExternalRedirectException(_redirectURL);
            }
            return form.getReturnUrlHelper(AuthenticationManager.getWelcomeURL());
        }
    }

    @RequiresNoPermission
    @IgnoresTermsOfUse
    @AllowedDuringUpgrade
    @IgnoresForbiddenProjectCheck
    public static class StopImpersonatingAction extends FormHandlerAction<ReturnUrlForm>
    {
        @Override
        public void validateCommand(ReturnUrlForm form, Errors errors)
        {
            if (!getUser().isImpersonated())
                errors.reject(ERROR_MSG, "Error: You are not impersonating!");
        }

        @Override
        public boolean handlePost(ReturnUrlForm form, BindException errors) throws Exception
        {
            SecurityManager.stopImpersonating(getViewContext().getRequest(), getUser().getPermissionsContext().getFactory());

            return true;
        }

        @Override
        public URLHelper getSuccessURL(ReturnUrlForm form)
        {
            return form.getReturnUrlHelper(AuthenticationManager.getWelcomeURL());
        }
    }

    @SuppressWarnings("unused")
    @RequiresNoPermission
    @IgnoresTermsOfUse
    @AllowedDuringUpgrade
    @IgnoresForbiddenProjectCheck
    public static class StopImpersonatingApiAction extends MutatingApiAction<Object>
    {
        @Override
        public void validateForm(Object o, Errors errors)
        {
            if (!getUser().isImpersonated())
                errors.reject(ERROR_MSG, "Error: You are not impersonating!");
        }

        @Override
        public Object execute(Object o, BindException errors) throws Exception
        {
            SecurityManager.stopImpersonating(getViewContext().getRequest(), getUser().getPermissionsContext().getFactory());

            return new ApiSimpleResponse("success", true);
        }
    }

    @SuppressWarnings("unused")
    @RequiresNoPermission
    @IgnoresTermsOfUse
    @AllowedDuringUpgrade
    @IgnoresForbiddenProjectCheck
    public static class LogoutApiAction extends MutatingApiAction<ReturnUrlForm>
    {
        @Override
        public Object execute(ReturnUrlForm form, BindException errors)
        {
            URLHelper redirectURL = SecurityManager.logoutUser(getViewContext().getRequest(), getUser(), form.getReturnUrlHelper(AppProps.getInstance().getHomePageActionURL()));
            ApiSimpleResponse response = new ApiSimpleResponse("success", true);
            if (null != redirectURL)
                response.put("redirectUrl", redirectURL.getURIString());
            return response;
        }
    }

    public static class SsoRedirectForm extends AbstractLoginForm
    {
        private int _configuration;

        public int getConfiguration()
        {
            return _configuration;
        }

        @SuppressWarnings("unused")
        public void setConfiguration(int configuration)
        {
            _configuration = configuration;
        }
    }

    private static abstract class BaseSsoRedirectAction extends SimpleViewAction<SsoRedirectForm>
    {
        protected abstract URLHelper getUrl(SSOAuthenticationConfiguration<?> configuration, ViewContext context);

        @Override
        public ModelAndView getView(SsoRedirectForm form, BindException errors)
        {
            // If we have a returnUrl or skipProfile param then create and stash LoginReturnProperties
            URLHelper returnUrl = form.getReturnUrlHelper();
            if (null != returnUrl || form.getSkipProfile())
            {
                LoginReturnProperties properties = new LoginReturnProperties(returnUrl, form.getUrlhash(), form.getSkipProfile());
                AuthenticationManager.setLoginReturnProperties(getViewContext().getRequestOrThrow(), properties);
            }

            final URLHelper url;
            int rowId = form.getConfiguration();
            SSOAuthenticationConfiguration<?> configuration = AuthenticationManager.getActiveSSOConfiguration(rowId);

            if (null == configuration)
                throw new NotFoundException("Authentication configuration is not valid");

            url = getUrl(configuration, getViewContext());

            // It's safe to bypass checking the external redirect allow list in this case because we are redirecting to
            // the administrator-provided URL from the SSO authentication configuration.
            throw new UnsafeExternalRedirectException(url);
        }

        @Override
        public final void addNavTrail(NavTree root)
        {
        }
    }

    @RequiresNoPermission
    @AllowedDuringUpgrade
    @IgnoresTermsOfUse
    // Always invoked in the root, so no need to ignore locked projects
    public static class SsoRedirectAction extends BaseSsoRedirectAction
    {
        @Override
        public ModelAndView getView(SsoRedirectForm form, BindException errors)
        {
            // If logged in then redirect immediately
            if (!getUser().isGuest())
                return HttpView.redirect(form.getReturnActionURL(AppProps.getInstance().getHomePageActionURL()));

            return super.getView(form, errors);
        }

        @Override
        protected URLHelper getUrl(SSOAuthenticationConfiguration<?> configuration, ViewContext context)
        {
            return configuration.getUrl(context);
        }
    }

    // Very similar to SsoRedirectAction, but needs different annotations, so we have two separate classes
    @RequiresLogin
    @IgnoresTermsOfUse
    public static class SsoReauthAction extends BaseSsoRedirectAction
    {
        @Override
        protected URLHelper getUrl(SSOAuthenticationConfiguration<?> configuration, ViewContext context)
        {
            return configuration.getReauthUrl(context);
        }
    }

    @SuppressWarnings("unused") // Called from client code
    @RequiresLogin
    public static class GetAuthenticationConfigurationAction extends ReadOnlyApiAction<ReturnUrlForm>
    {
        @Override
        public Object execute(ReturnUrlForm form, BindException errors)
        {
            PrimaryAuthenticationConfiguration<?> configuration = AuthenticationManager.getConfiguration(getViewContext().getSession());
            if (configuration == null)
            {
                throw new NotFoundException("Configuration was not found" + CONFIGURATION_ADVICE);
            }
            if (!configuration.isEnabled())
            {
                throw new NotFoundException("Configuration is no longer active" + CONFIGURATION_ADVICE);
            }
            JSONObject resp = new JSONObject();
            resp.put("description", configuration.getDescription());
            LoginUrls urls = urlProvider(LoginUrls.class);
            @Nullable ActionURL reauthUrl = configuration instanceof SSOAuthenticationConfiguration<?> sso ?
                (sso.isReauthenticationSupported() ? urls.getSSOReauthURL(sso, form.getReturnActionURL()) : null) :
                urls.getForceReauthURL(getContainer(), true, form.getReturnActionURL());
            resp.put("reauthUrl", reauthUrl != null ? reauthUrl.getLocalURIString() : null);
            return success(resp);
        }
    }

    private static final String CONFIGURATION_ADVICE = ". Please Sign Out and Sign In again.";

    public static final String PASSWORD1_TEXT_FIELD_NAME = "password";
    public static final String PASSWORD2_TEXT_FIELD_NAME = "password2";

    public abstract class AbstractSetPasswordAction extends FormViewAction<SetPasswordForm>
    {
        protected User _user = null;
        protected boolean _unrecoverableError = false;
        protected URLHelper _successUrl = null;

        @Override
        public void validateCommand(SetPasswordForm form, Errors errors)
        {
            _user = getTargetUser(form);
            verify(form, errors);
        }

        protected @Nullable User getTargetUser(SetPasswordForm form)
        {
            return form.getUser();
        }

        protected void verifyBeforeView(SetPasswordForm form, boolean reshow, BindException errors) throws RedirectException
        {
            if (!reshow)
                validateCommand(form, errors);

            if (errors.hasErrors())
            {
                if (_unrecoverableError)
                    _log.warn("Verification failed: {}", form.getEmail());
                else
                    _log.warn("Password entry error: {}", form.getEmail());
            }
        }

        protected String getEmailForForm(SetPasswordForm form)
        {
            return null != _user ? _user.getEmail() : null;
        }

        @Override
        public ModelAndView getView(SetPasswordForm form, boolean reshow, BindException errors) throws Exception
        {
            verifyBeforeView(form, reshow, errors);

            NamedObjectList nonPasswordInputs = getNonPasswordInputs(form);
            NamedObjectList passwordInputs = getPasswordInputs(form);
            String buttonText = getButtonText();
            SetPasswordBean bean = new SetPasswordBean(
                    form, getEmailForForm(form), _unrecoverableError, getSuccessMessageSupplier(form),
                    nonPasswordInputs, passwordInputs, getClass(), isCancellable(form),
                    buttonText, getTitle()
            );
            JspView<SetPasswordBean> view = new JspView<>("/org/labkey/core/login/setPassword.jsp", bean, errors);

            PageConfig page = getPageConfig();
            page.setTemplate(PageConfig.Template.Dialog);
            page.setTitle(getTitle());
            page.setIncludeLoginLink(false);
            page.setIncludeSearch(false);

            // If we have a returnUrl or skipProfile param then create and stash LoginReturnProperties
            URLHelper returnUrl = form.getReturnUrlHelper();
            if (null != returnUrl || form.getSkipProfile())
            {
                LoginReturnProperties properties = new LoginReturnProperties(returnUrl, form.getUrlhash(), form.getSkipProfile());
                AuthenticationManager.setLoginReturnProperties(getViewContext().getRequestOrThrow(), properties);
            }

            // If we're going to display the form, then set focus on the first input.
            if (!_unrecoverableError)
            {
                String firstInput = (String)(nonPasswordInputs.isEmpty() ? passwordInputs.get(0) : nonPasswordInputs.get(0));
                page.setFocusId(firstInput);
            }

            return view;
        }

        @Override
        public boolean handlePost(SetPasswordForm form, BindException errors) throws Exception
        {
            AuthenticationResult result = attemptSetPassword(_user, form.getReturnUrlHelper(), getAuditMessage(), clearVerification(), errors);

            if (errors.hasErrors())
                return false;
            if (result != null)
                _successUrl = result.getRedirectURL();
            return true;
        }

        @Override
        public URLHelper getSuccessURL(SetPasswordForm form)
        {
            return _successUrl;
        }

        @Override
        public void addNavTrail(NavTree root)
        {
        }

        protected NamedObjectList getNonPasswordInputs(SetPasswordForm form)
        {
            return new NamedObjectList();
        }

        protected String getTitle()
        {
            return "Choose a Password";
        }

        protected String getButtonText()
        {
            return "Set Password";
        }

        protected abstract void verify(SetPasswordForm form, Errors errors);
        protected abstract Supplier<String> getSuccessMessageSupplier(SetPasswordForm form);
        protected abstract NamedObjectList getPasswordInputs(SetPasswordForm form);
        protected boolean clearVerification()
        {
            return false;
        }
        protected abstract String getAuditMessage();
        protected abstract boolean isCancellable(SetPasswordForm form);
    }

    private AuthenticationResult attemptSetPassword(User affectedUser, URLHelper returnUrlHelper, String auditMessage, boolean clearVerification, BindException errors) throws InvalidEmailException
    {
        HttpServletRequest request = getViewContext().getRequest();
        // TODO: This is unreliable... e.g., the "change password via email validation" scenario isn't considered a
        // change, so messaging and audit text is off. Actions should explicitly determine whether this is a change
        // operation vs. an initial password. Need a flag or perhaps separate actions.
        boolean changeOperation = Strings.CI.startsWith(auditMessage, "change");

        return DbLoginService.get().attemptSetPassword(getContainer(), getUser(), request.getParameter("password"), request.getParameter("password2"), request, affectedUser, returnUrlHelper, auditMessage, clearVerification, changeOperation, errors);
    }

    @RequiresNoPermission
    @AllowedDuringUpgrade
    @IgnoresForbiddenProjectCheck
    public class SetPasswordAction extends AbstractSetPasswordAction
    {
        @Override
        protected void verify(SetPasswordForm form, Errors errors)
        {
            _user = attemptVerification(form, errors);
            if (null == _user)
                _unrecoverableError = true;
        }

        @Override
        protected Supplier<String> getSuccessMessageSupplier(SetPasswordForm form)
        {
            return () -> "Your email address (" + _user.getEmail() + ") has been verified! Create an account password below.";
        }

        @Override
        protected boolean isCancellable(SetPasswordForm form)
        {
            return false;
        }

        @Override
        protected NamedObjectList getPasswordInputs(SetPasswordForm form)
        {
            NamedObjectList list = new NamedObjectList();
            list.put(new SimpleNamedObject("Password", PASSWORD1_TEXT_FIELD_NAME));
            list.put(new SimpleNamedObject("Confirm Password", PASSWORD2_TEXT_FIELD_NAME));

            return list;
        }

        @Override
        protected boolean clearVerification()
        {
            return true;
        }

        @Override
        protected String getAuditMessage()
        {
            return "Verified and chose a password.";
        }

        @Override
        public URLHelper getSuccessURL(SetPasswordForm form)
        {
            return null;
        }

        @Override
        public ModelAndView getSuccessView(SetPasswordForm form)
        {
            if (null == _successUrl)
                _successUrl = AppProps.getInstance().getHomePageActionURL();

            // Issue 33599: allow the returnUrl for this action to redirect to an absolute URL (ex. labkey.org back to accounts.trial.labkey.host)
            throw new ExternalRedirectException(_successUrl);
        }
    }

    // Return the user associated with the verification token if there's a match, otherwise return null
    private static @Nullable User attemptVerification(SetPasswordForm form, Errors errors)
    {
        String verification = form.getVerification();
        User user = LoginManager.verify(verification);
        boolean isVerified = user != null;

        LoginController.checkVerificationErrors(isVerified, user, verification, errors);

        return isVerified && !errors.hasErrors() ? user : null;
    }

    public static void checkVerificationErrors(boolean isVerified, User user, String verification, Errors errors)
    {
        if (isVerified)
        {
            if (!user.isActive())
            {
                errors.reject("setPassword", "This user account has been deactivated. Please contact a system "
                        + "administrator if you need to reactivate this account.");
            }
        }
        else
        {
            // Verification failed. Inspect the verification token to provide a bit of guidance.
            if (null == verification)
                errors.reject("setPassword", "Verification failed. The verification parameter is missing. Make sure you've copied the entire link into your browser's address bar.");
            else if (verification.length() < LoginManager.TEMP_PASSWORD_LENGTH)
                errors.reject("setPassword", "Verification failed. The verification parameter is shorter than expected. Make sure you've copied the entire link into your browser's address bar.");
            else
                errors.reject("setPassword", "Verification failed. The link may have expired or already been used. Request a new one if needed.");
        }
    }

    @RequiresNoPermission
    @AllowedDuringUpgrade
    @AllowedBeforeInitialUserIsSet
    public class InitialUserAction extends AbstractSetPasswordAction
    {
        @Override
        protected void verify(SetPasswordForm form, Errors errors)
        {
            if (!UserManager.hasNoRealUsers())
                throw new RedirectException(AdminController.getModuleStatusURL(null));

            _unrecoverableError = false;
        }

        @Override
        protected void verifyBeforeView(SetPasswordForm form, boolean reshow, BindException errors) throws RedirectException
        {
            verify(form, errors);
        }

        @Override
        protected Supplier<String> getSuccessMessageSupplier(SetPasswordForm form)
        {
            return () -> "Welcome! We see that this is your first time logging in. This wizard will guide you through " +
                    "creating a Site Administrator account that has full control over this server, installing the modules " +
                    "required to use LabKey Server, and setting some basic configuration.";
        }

        @Override
        protected NamedObjectList getNonPasswordInputs(SetPasswordForm form)
        {
            NamedObjectList list = new NamedObjectList();
            list.put(new SimpleNamedObject("Email", "email", form.getEmail()));

            return list;
        }

        @Override
        protected NamedObjectList getPasswordInputs(SetPasswordForm form)
        {
            NamedObjectList list = new NamedObjectList();
            list.put(new SimpleNamedObject("Password", PASSWORD1_TEXT_FIELD_NAME));
            list.put(new SimpleNamedObject("Confirm Password", PASSWORD2_TEXT_FIELD_NAME));

            return list;
        }

        @Override
        protected String getAuditMessage()
        {
            // Put it here to get ordering right... "Added to the system" gets logged before first login
            return "Added to the system via the initial user page.";
        }

        @Override
        public ModelAndView getView(SetPasswordForm form, boolean reshow, BindException errors) throws Exception
        {
            ModelAndView result = super.getView(form, reshow, errors);
            getPageConfig().setNavTrail(AdminController.getInstallUpgradeWizardSteps());
            getPageConfig().setTitle("Account Setup");
            getPageConfig().setTemplate(PageConfig.Template.Wizard);
            return result;
        }

        @Override
        public boolean handlePost(SetPasswordForm form, BindException errors) throws Exception
        {
            boolean success = false;
            DbScope scope = CoreSchema.getInstance().getSchema().getScope();

            // All initial user creation steps need to be transacted
            try (DbScope.Transaction transaction = scope.ensureTransaction())
            {
                ValidEmail email = new ValidEmail(form.getEmail());

                synchronized (ModuleLoader.SCRIPT_RUNNING_LOCK)
                {
                    // Add the initial user
                    SecurityManager.NewUserStatus newUserBean = SecurityManager.addUser(email, null);
                    _user = newUserBean.getUser();
                    // Set the password
                    success = super.handlePost(form, errors);

                    // If successful, add audit event, make site admin, set some properties based on email domain, and commit
                    if (success)
                    {
                        MutableSecurityPolicy policy = new MutableSecurityPolicy(ContainerManager.getRoot());
                        policy.addRoleAssignment(_user, SiteAdminRole.class);
                        SecurityPolicyManager.savePolicy(policy, User.getAdminServiceUser());

                        if (!LookAndFeelProperties.getInstance(ContainerManager.getRoot()).hasSystemEmailAddress())
                        {
                            // set default "from" address for system emails to first registered user, but don't stomp
                            // over a value that might have been set by a startup property (issue 42865)
                            WriteableLookAndFeelProperties laf = LookAndFeelProperties.getWriteableInstance(ContainerManager.getRoot());
                            laf.setSystemEmailAddress(newUserBean.getEmail());
                            laf.save();
                        }

                        //set default domain to user email domain
                        String userEmailAddress = newUserBean.getEmail().getEmailAddress();
                        int atSign = userEmailAddress.indexOf("@");

                        //did user most likely enter a valid email address? if so, set default domain
                        if (atSign > 0 && atSign < userEmailAddress.length() - 1)
                        {
                            String defaultDomain = userEmailAddress.substring(atSign + 1);
                            AuthenticationManager.setDefaultDomain(getUser(), defaultDomain);
                        }

                        transaction.commit();
                    }
                }
            }
            catch (InvalidEmailException e)
            {
                errors.rejectValue("email", ERROR_MSG, "'" + StringUtils.trimToEmpty(form.getEmail()) + "' is not a valid email address. Please enter an email address in this form: user@domain.tld");
            }
            catch (UserManagementException e)
            {
                errors.reject(ERROR_MSG, "Unable to create user '" + e.getEmail() + "': " + e.getMessage());
            }

            return success;
        }

        @Override
        protected boolean isCancellable(SetPasswordForm form)
        {
            return false;
        }

        @Override
        protected String getTitle()
        {
            return "Register First User";
        }

        @Override
        protected String getButtonText()
        {
            return "Next";
        }

        @Override
        protected String getEmailForForm(SetPasswordForm form)
        {
            return null;
        }

        @Override
        public URLHelper getSuccessURL(SetPasswordForm form)
        {
            // Call super to login the admin user, but ignore the usual password reset redirect
            super.getSuccessURL(form);

            // Always go to module status to continue the wizard
            return AdminController.getModuleStatusURL(null);
        }
    }

    @RequiresNoPermission
    @AllowedDuringUpgrade
    @IgnoresForbiddenProjectCheck
    // @CSRF don't need CSRF for actions that require a password
    public class ChangePasswordAction extends AbstractSetPasswordAction
    {
        private PendingPasswordChange _pending = null;

        @Override
        protected @Nullable User getTargetUser(SetPasswordForm form)
        {
            _pending = AuthenticationManager.getPendingPasswordChange(getViewContext().getRequestOrThrow());
            return getChangePasswordUser(_pending);
        }

        @Override
        protected void verify(SetPasswordForm form, Errors errors)
        {
            _unrecoverableError = validateChangePassword(_user, errors);
        }

        @Override
        protected String getTitle()
        {
            return "Change Password";
        }

        @Override
        protected Supplier<String> getSuccessMessageSupplier(SetPasswordForm form)
        {
            return () -> null != _pending ? _pending.message() : null;
        }

        @Override
        protected boolean isCancellable(SetPasswordForm form)
        {
            // A forced change must complete before login does
            return null == _pending;
        }

        @Override
        protected NamedObjectList getPasswordInputs(SetPasswordForm form)
        {
            NamedObjectList list = new NamedObjectList();
            // A forced change already verified the password and any MFA during this login
            if (null == _pending)
                list.put(new SimpleNamedObject("Old Password", "oldPassword"));
            list.put(new SimpleNamedObject("New Password", PASSWORD1_TEXT_FIELD_NAME));
            list.put(new SimpleNamedObject("Confirm New Password", PASSWORD2_TEXT_FIELD_NAME));

            return list;
        }

        @Override
        protected String getAuditMessage()
        {
            return "Changed password.";
        }

        @Override
        public boolean handlePost(SetPasswordForm form, BindException errors) throws Exception
        {
            // Verify the old password on post
            HttpServletRequest request = getViewContext().getRequest();
            String oldPassword = request.getParameter("oldPassword");
            if (null != _pending || isOldPasswordMatch(_user, oldPassword, errors))
                return super.handlePost(form, errors);
            else
                return false;
        }
    }

    // Rejects an invalid new password before checking the old one, so a rule error can't confirm a guessed old password
    private boolean isOldPasswordMatch(User user, String oldPassword, BindException errors)
    {
        HttpServletRequest request = getViewContext().getRequest();
        Collection<String> messages = new LinkedList<>();
        String password = StringUtils.trimToEmpty(request.getParameter(PASSWORD1_TEXT_FIELD_NAME));
        String password2 = StringUtils.trimToEmpty(request.getParameter(PASSWORD2_TEXT_FIELD_NAME));

        if (!DbLoginService.get().getPasswordRule().isValidToStoreForAnyUser(password, password2, true, messages))
        {
            messages.forEach(message -> errors.reject("setPassword", message));
            return false;
        }

        PrimaryAuthenticationResult result = LoginManager.verifyCurrentPassword(request, user, oldPassword);

        return switch (result.getStatus())
        {
            case Success -> true;
            case BadCredentials ->
            {
                errors.reject("password", "Incorrect old password.");
                yield false;
            }
            default ->
            {
                result.getStatus().addUserErrorMessage(errors, result, null, null, DisplayLocation.WebUI);
                yield false;
            }
        };
    }

    // GH Issue 1829: the request never names the account, so a signed-out caller can't read or change another user's
    private @NotNull User getChangePasswordUser(@Nullable PendingPasswordChange pending)
    {
        if (null != pending)
            return pending.user();

        if (getUser().isGuest())
            throw new UnauthorizedException();

        return getUser();
    }

    private boolean validateChangePassword(User user, Errors errors)
    {
        if (!LoginManager.loginExists(user))
        {
            errors.reject("setPassword", "User does not have a password.");
            return true;
        }

        // Issue 33321: this action does make sense if the server is set to auto redirect from the login page
        if (AuthenticationManager.getAutoRedirectSSOAuthConfiguration() != null)
        {
            errors.reject("setPassword", "This action is invalid for a server set to use SSO auto redirect.");
            return true;
        }

        return false;
    }

    public static class SetPasswordBean
    {
        public final String email;
        public final SetPasswordForm form;
        public final boolean unrecoverableError;
        public final Supplier<String> successMessageSupplier;
        public final NamedObjectList nonPasswordInputs;
        public final NamedObjectList passwordInputs;
        public final Class<? extends AbstractSetPasswordAction> action;
        public final boolean cancellable;
        public final String buttonText;
        public final String title;

        // TODO switch to builder pattern
        private SetPasswordBean(SetPasswordForm form, @Nullable String emailForForm, boolean unrecoverableError,
                                Supplier<String> successMessageSupplier, NamedObjectList nonPasswordInputs, NamedObjectList passwordInputs,
                                Class<? extends AbstractSetPasswordAction> clazz, boolean cancellable,
                                String buttonText, String title)
        {
            this.form = form;
            this.email = emailForForm;
            this.unrecoverableError = unrecoverableError;
            this.successMessageSupplier = successMessageSupplier;
            this.nonPasswordInputs = nonPasswordInputs;
            this.passwordInputs = passwordInputs;
            this.action = clazz;
            this.cancellable = cancellable;
            this.buttonText = buttonText;
            this.title = title;
        }
    }

    public static class SetPasswordForm extends AbstractLoginForm
    {
        private String _email;
        private String _verification;

        public String getEmail()
        {
            return _email;
        }

        @SuppressWarnings({"UnusedDeclaration"})
        public void setEmail(String email)
        {
            _email = email;
        }

        public String getVerification()
        {
            return _verification;
        }

        @SuppressWarnings({"UnusedDeclaration"})
        public void setVerification(String verification)
        {
            _verification = verification;
        }

        @Nullable User getUser()
        {
            return LoginManager.verify(_verification);
        }
    }

    @RequiresNoPermission
    @AllowedDuringUpgrade
    @IgnoresForbiddenProjectCheck
    public class ResetPasswordAction extends FormViewAction<LoginForm>
    {
        private JspView<?> _finishView = null;

        @Override
        public void validateCommand(LoginForm form, Errors errors)
        {
            // All validation is handled in attemptReset()
        }

        @Override
        public ModelAndView getView(LoginForm form, boolean reshow, BindException errors)
        {
            getPageConfig().setTemplate(PageConfig.Template.Dialog);
            getPageConfig().setTitle("Reset Password");
            getPageConfig().setIncludeLoginLink(false);
            getPageConfig().setIncludeSearch(false);
            getPageConfig().setNoIndex();

            setHelpTopic("passwordReset");

            if (null != _finishView)
                return _finishView;

            JspView<LoginForm> view = new JspView<>("/org/labkey/core/login/resetPassword.jsp", form, errors);

            if (null == form.getEmail())
            {
                form.setEmail(getEmailFromCookie(getViewContext().getRequestOrThrow()));
            }

            return view;
        }

        @Override
        public boolean handlePost(LoginForm form, BindException errors)
        {
            Pair<Boolean, String> pair = attemptPasswordReset(form.getEmail(), form.getProvider());

            if (pair.first)
                _finishView = new JspView<>("/org/labkey/core/login/finishResetPassword.jsp", pair.second);
            else
                errors.reject("reset", pair.second);

            return false;
        }

        @Override
        public ActionURL getSuccessURL(LoginForm loginForm)
        {
            return null;
        }

        @Override
        public void addNavTrail(NavTree root)
        {
            root.addChild("Reset Password");
        }
    }

    @AdminConsoleAction(AdminOperationsPermission.class)
    public static class ConfigureAction extends SimpleViewAction<ReturnUrlForm>
    {
        @Override
        public ModelAndView getView(ReturnUrlForm form, BindException errors)
        {
            return ModuleHtmlView.get(ModuleLoader.getInstance().getModule("core"), ModuleHtmlView.getGeneratedViewPath("AuthenticationConfiguration"));
        }

        @Override
        public void addNavTrail(NavTree root)
        {
            setHelpTopic("authenticationModule");
            urlProvider(AdminUrls.class).addAdminNavTrail(root, "Authentication Configuration", getClass(), getContainer());
        }
    }

    @RequiresPermission(AdminOperationsPermission.class)
    public static class SaveSettingsAction extends MutatingApiAction<SaveSettingsForm>
    {
        @Override
        public Object execute(SaveSettingsForm form, BindException errors) throws Exception
        {
            AuthenticationManager.saveAuthSettings(getUser(), Map.of(
                ALLOW_GUEST_ACCESS_KEY, form.isAllowGuestAccess(),
                SELF_REGISTRATION_KEY, form.isSelfRegistration(),
                SELF_SERVICE_EMAIL_CHANGES_KEY, form.isSelfServiceEmailChanges(),
                AUTO_CREATE_ACCOUNTS_KEY, form.isAutoCreateAccounts()
            ));

            AuthenticationManager.setDefaultDomain(getUser(), form.getDefaultDomain());
            if (AuthenticationManager.saveLoginAttemptSettings(getUser(), form.isLoginAttemptEnabled(), form.getLoginAttemptLimit(), form.getLoginAttemptPeriod(), form.getLoginAttemptResetTime()))
                LoginAttemptDisableLoginProvider.reloadCache();

            // rowId arrays will be posted only if they are dirty
            AuthenticationManager.reorderConfigurations(getUser(), "LDAP", form.getFormConfigurations());
            AuthenticationManager.reorderConfigurations(getUser(), "SSO", form.getSsoConfigurations());
            AuthenticationManager.reorderConfigurations(getUser(), "Secondary", form.getSecondaryConfigurations());

            return new ApiSimpleResponse("success", true);
        }
    }

    public static class SaveSettingsForm
    {
        private boolean _allowGuestAccess;
        private boolean _selfRegistration;
        private boolean _selfServiceEmailChanges;
        private boolean _autoCreateAccounts;
        private String _defaultDomain;
        private boolean _loginAttemptEnabled;
        private int _loginAttemptLimit = 3;
        private int _loginAttemptPeriod = 30;
        private int _loginAttemptResetTime = 5;
        private int[] _formConfigurations;
        private int[] _ssoConfigurations;
        private int[] _secondaryConfigurations;

        public boolean isAllowGuestAccess()
        {
            return _allowGuestAccess;
        }

        @SuppressWarnings("unused")
        public void setAllowGuestAccess(boolean allowGuestAccess)
        {
            _allowGuestAccess = allowGuestAccess;
        }

        public boolean isSelfRegistration()
        {
            return _selfRegistration;
        }

        @SuppressWarnings("unused")
        public void setSelfRegistration(boolean selfRegistration)
        {
            _selfRegistration = selfRegistration;
        }

        public boolean isSelfServiceEmailChanges()
        {
            return _selfServiceEmailChanges;
        }

        @SuppressWarnings("unused")
        public void setSelfServiceEmailChanges(boolean selfServiceEmailChanges)
        {
            _selfServiceEmailChanges = selfServiceEmailChanges;
        }

        public boolean isAutoCreateAccounts()
        {
            return _autoCreateAccounts;
        }

        @SuppressWarnings("unused")
        public void setAutoCreateAccounts(boolean autoCreateAccounts)
        {
            _autoCreateAccounts = autoCreateAccounts;
        }

        public String getDefaultDomain()
        {
            return _defaultDomain;
        }

        @SuppressWarnings("unused")
        public void setDefaultDomain(String defaultDomain)
        {
            _defaultDomain = defaultDomain;
        }

        public boolean isLoginAttemptEnabled()
        {
            return _loginAttemptEnabled;
        }

        @SuppressWarnings("unused")
        public void setLoginAttemptEnabled(boolean loginAttemptEnabled)
        {
            _loginAttemptEnabled = loginAttemptEnabled;
        }

        public int getLoginAttemptLimit()
        {
            return _loginAttemptLimit;
        }

        @SuppressWarnings("unused")
        public void setLoginAttemptLimit(int loginAttemptLimit)
        {
            _loginAttemptLimit = loginAttemptLimit;
        }

        public int getLoginAttemptPeriod()
        {
            return _loginAttemptPeriod;
        }

        @SuppressWarnings("unused")
        public void setLoginAttemptPeriod(int loginAttemptPeriod)
        {
            _loginAttemptPeriod = loginAttemptPeriod;
        }

        public int getLoginAttemptResetTime()
        {
            return _loginAttemptResetTime;
        }

        @SuppressWarnings("unused")
        public void setLoginAttemptResetTime(int loginAttemptResetTime)
        {
            _loginAttemptResetTime = loginAttemptResetTime;
        }

        public int[] getFormConfigurations()
        {
            return _formConfigurations;
        }

        @SuppressWarnings("unused")
        public void setFormConfigurations(int[] formConfigurations)
        {
            _formConfigurations = formConfigurations;
        }

        public int[] getSsoConfigurations()
        {
            return _ssoConfigurations;
        }

        @SuppressWarnings("unused")
        public void setSsoConfigurations(int[] ssoConfigurations)
        {
            _ssoConfigurations = ssoConfigurations;
        }

        public int[] getSecondaryConfigurations()
        {
            return _secondaryConfigurations;
        }

        @SuppressWarnings("unused")
        public void setSecondaryConfigurations(int[] secondaryConfigurations)
        {
            _secondaryConfigurations = secondaryConfigurations;
        }
    }

    // TODO: Turn into an API action -- tests use this as a convenience
    @RequiresPermission(AdminOperationsPermission.class)
    public static class SetAuthenticationParameterAction extends FormHandlerAction<AuthParameterForm>
    {
        @Override
        public void validateCommand(AuthParameterForm form, Errors errors)
        {
        }

        @Override
        public boolean handlePost(AuthParameterForm form, BindException errors) throws Exception
        {
            AuthenticationManager.saveAuthSetting(getUser(), form.getParameter(), form.isEnabled());
            return true;
        }

        @Override
        public URLHelper getSuccessURL(AuthParameterForm form)
        {
            return null;
        }
    }

    public static class AuthParameterForm
    {
        private String _parameter;
        private boolean _enabled;

        public boolean isEnabled()
        {
            return _enabled;
        }

        public void setEnabled(boolean enabled)
        {
            _enabled = enabled;
        }

        public String getParameter()
        {
            return _parameter;
        }

        public void setParameter(String parameter)
        {
            _parameter = parameter;
        }
    }

    public static class DeleteConfigurationForm
    {
        private int _configuration;

        public int getConfiguration()
        {
            return _configuration;
        }

        public void setConfiguration(int configuration)
        {
            _configuration = configuration;
        }
    }

    @RequiresPermission(AdminOperationsPermission.class)
    public static class DeleteConfigurationAction extends MutatingApiAction<DeleteConfigurationForm>
    {
        @Override
        public Object execute(DeleteConfigurationForm form, BindException errors) throws Exception
        {
            AuthenticationManager.deleteConfiguration(getUser(), form.getConfiguration());
            return new ApiSimpleResponse("success", true);
        }
    }

    @RequiresPermission(AdminOperationsPermission.class)
    public static class SaveDbLoginPropertiesAction extends MutatingApiAction<SaveDbLoginPropertiesForm>
    {
        @Override
        public void validateForm(SaveDbLoginPropertiesForm form, Errors errors)
        {
            try
            {
                PasswordRule.valueOf(form.getStrength());
            }
            catch (IllegalArgumentException ex)
            {
                throw new ApiUsageException("Invalid password strength: " + form.getStrength());
            }

            try
            {
                PasswordExpiration.valueOf(form.getExpiration());
            }
            catch (IllegalArgumentException ex)
            {
                throw new ApiUsageException("Invalid password expiration: " + form.getExpiration());
            }
        }

        @Override
        public Object execute(SaveDbLoginPropertiesForm form, BindException errors) throws Exception
        {
            DbLoginManager.saveProperties(getUser(), form);
            return new ApiSimpleResponse("success", true);
        }
    }

    public static class SaveDbLoginPropertiesForm
    {
        private String _strength;
        private String _expiration;

        public String getStrength()
        {
            return _strength;
        }

        @SuppressWarnings("unused")
        public void setStrength(String strength)
        {
            _strength = strength;
        }

        public String getExpiration()
        {
            return _expiration;
        }

        @SuppressWarnings("unused")
        public void setExpiration(String expiration)
        {
            _expiration = expiration;
        }
    }

    @RequiresPermission(TroubleshooterPermission.class)
    public static class GetDbLoginPropertiesAction extends ReadOnlyApiAction<Object>
    {
        @Override
        public Object execute(Object o, BindException errors) throws Exception
        {
            Map<String, Object> map = Map.of(
                "currentSettings", Map.of(
                    "strength", DbLoginService.get().getPasswordRule(),
                    "expiration", DbLoginManager.getPasswordExpiration()
                    ),
                "passwordRules", Arrays.stream(PasswordRule.values()).map(rule->Map.of(rule.name(), rule.getFullRuleHtml())).toArray(),
                "helpLink", new HelpTopic("configDbLogin").getHelpTopicHref()
            );
            return new ApiSimpleResponse(map);
        }
    }

    @SuppressWarnings("unused")
    @RequiresNoPermission
    @IgnoresTermsOfUse
    @IgnoresForbiddenProjectCheck
    @AllowedDuringUpgrade
    @AllowedBeforeInitialUserIsSet
    public static class WhoAmIAction extends ReadOnlyApiAction<Object>
    {
        @Override
        public ApiResponse execute(Object o, BindException errors)
        {
            User user = getUser();
            ApiSimpleResponse res = new ApiSimpleResponse();
            res.put("id", user.getUserId());
            res.put("displayName", user.getDisplayName(user));
            res.put("email", user.getEmail());
            res.put("CSRF", CSRFUtil.getExpectedToken(getViewContext()));
            res.put("impersonated", user.isImpersonated());
            res.put("success", true);
            return res;
        }
    }

    @RequiresPermission(TroubleshooterPermission.class)
    public static class InitialMountAction extends ReadOnlyApiAction<Object>
    {
        @Override
        public ApiResponse execute(Object o, BindException errors)
        {
            Map<String, Object> globalSettings = Map.of(
                ALLOW_GUEST_ACCESS_KEY, AuthenticationManager.isGuestAccessAllowed(),
                SELF_REGISTRATION_KEY, AuthenticationManager.isRegistrationEnabled(),
                SELF_SERVICE_EMAIL_CHANGES_KEY, AuthenticationManager.isSelfServiceEmailChangesEnabled(),
                AUTO_CREATE_ACCOUNTS_KEY, AuthenticationManager.isAutoCreateAccountsEnabled(),
                DEFAULT_DOMAIN, AuthenticationManager.getDefaultDomain(),
                LOGIN_ATTEMPT_ENABLED_KEY, AuthenticationManager.isLoginAttemptControlEnabled(),
                LOGIN_ATTEMPT_LIMIT_KEY, String.valueOf(AuthenticationManager.getLoginAttemptLimit()),
                LOGIN_ATTEMPT_PERIOD_KEY, String.valueOf(AuthenticationManager.getLoginAttemptPeriod()),
                LOGIN_ATTEMPT_RESET_TIME_KEY, String.valueOf(AuthenticationManager.getLoginAttemptResetTime())
            );

            // Primary providers
            Map<String, Map<String, Object>> primaryProviders = AuthenticationManager.getAllPrimaryProviders().stream()
                .filter(ap->!ap.isPermanent())
                .sorted(Comparator.comparing(AuthenticationProvider::getName))
                .collect(LabKeyCollectors.toLinkedMap(AuthenticationProvider::getName, ap->{
                    Map<String, Object> m = getProviderMap(ap);
                    m.put("sso", ap instanceof SSOAuthenticationProvider);
                    return m;
                }));

            // SSO configurations
            JSONArray ssoConfigurations = AuthenticationConfigurationCache.getConfigurations(SSOAuthenticationConfiguration.class).stream()
                .map(AuthenticationManager::getSsoConfigurationMap)
                .collect(LabKeyCollectors.toJSONArray());

            // Login form configurations
            JSONArray formConfigurations = AuthenticationConfigurationCache.getConfigurations(LoginFormAuthenticationConfiguration.class).stream()
                .map(AuthenticationManager::getConfigurationMap)
                .collect(LabKeyCollectors.toJSONArray());

            // Secondary providers
            Map<String, Map<String, Object>> secondaryProviders = AuthenticationManager.getAllSecondaryProviders().stream()
                .sorted(Comparator.comparing(AuthenticationProvider::getName))
                .collect(LabKeyCollectors.toLinkedMap(AuthenticationProvider::getName, this::getProviderMap));

            // Secondary configurations
            JSONArray secondaryConfigurations = AuthenticationConfigurationCache.getConfigurations(SecondaryAuthenticationConfiguration.class).stream()
                .map(AuthenticationManager::getConfigurationMap)
                .collect(LabKeyCollectors.toJSONArray());

            ApiSimpleResponse res = new ApiSimpleResponse();
            res.put("globalSettings", globalSettings);
            res.put("canEdit", getContainer().hasPermission(getUser(), AdminOperationsPermission.class));
            res.put("helpLink", new HelpTopic("authenticationModule"));

            res.put("primaryProviders", primaryProviders);
            res.put("ssoConfigurations", ssoConfigurations);
            res.put("formConfigurations", formConfigurations);

            res.put("secondaryProviders", secondaryProviders);
            res.put("secondaryConfigurations", secondaryConfigurations);

            return res;
        }

        private Map<String, Object> getProviderMap(AuthenticationProvider ap)
        {
            Map<String, Object> m = new HashMap<>();
            m.put("description", ap.getDescription());
            m.put("helpLink", new HelpTopic(ap.getHelpTopic()));
            ActionURL saveLink = ap.getSaveLink();
            if (null != saveLink)
                m.put("saveLink", saveLink);
            ActionURL testLink = ap.getTestLink();
            if (null != testLink)
                m.put("testLink", testLink);
            m.put("settingsFields", ap.getSettingsFields());
            m.put("allowInsert", ap.allowInsert());
            return m;
        }
    }

    /**
     * Simple action for verifying proper CSRF token handling from external scripts and programs. Referenced in the
     * <a href="https://www.labkey.org/Documentation/wiki-page.view?name=remoteAPIs">HTTP Interface docs</a>
     */
    @SuppressWarnings("unused")
    @RequiresNoPermission
    @CSRF(CSRF.Method.ALL)
    public static class CsrfAction extends ReadOnlyApiAction<Object>
    {
        @Override
        public ApiResponse execute(Object o, BindException errors)
        {
            ApiSimpleResponse res = new ApiSimpleResponse();
            res.put("success", true);
            return res;
        }
    }

    public static class PasswordForm
    {
        private String _password;
        private String _email;

        public String getPassword()
        {
            return _password;
        }

        public void setPassword(String password)
        {
            _password = password;
        }

        public String getEmail()
        {
            return _email;
        }

        public void setEmail(String email)
        {
            _email = email;
        }
    }

    @SuppressWarnings("unused") // Called from setPassword.jsp
    @RequiresNoPermission
    @AllowedDuringUpgrade
    @AllowedBeforeInitialUserIsSet
    @IgnoresForbiddenProjectCheck
    public static class GetPasswordScoreAction extends ReadOnlyApiAction<PasswordForm>
    {
        @Override
        public Object execute(PasswordForm form, BindException errors) throws Exception
        {
            String email = form.getEmail();
            User user = null;

            if (email != null)
            {
                try
                {
                    user = UserManager.getUser(new ValidEmail(email));
                }
                catch (InvalidEmailException e)
                {
                    // Ignore
                }
            }

            // If user doesn't exist (initial user case) or email is invalid, pass in a fake user to filter the email address
            if (null == user)
                user = new User(form.getEmail(), -9999);

            return Map.of("score", EntropyPasswordValidator.score(StringUtils.trimToEmpty(form.getPassword()), user));
        }
    }

    public static class TestCase extends AbstractActionPermissionTest
    {
        @Override
        public void testActionPermissions()
        {
            User user = TestContext.get().getUser();
            assertTrue(user.hasSiteAdminPermission());

            // @RequiresPermission(AdminOperationsPermission.class)
            assertForAdminOperationsPermission(user,
                new DeleteConfigurationAction(),
                new SaveDbLoginPropertiesAction(),
                new SaveSettingsAction(),
                new SetAuthenticationParameterAction()
            );

            // @AdminConsoleAction
            assertForAdminPermission(ContainerManager.getRoot(), user,
                new ConfigureAction(),
                new InitialMountAction(),
                new GetDbLoginPropertiesAction()
            );
        }
    }

    public static class ResetPasswordTestCase extends AbstractContainerScopingTest
    {
        private static final String MOCK_REMOTE_ADDRESS = new MockHttpServletRequest().getRemoteAddr();

        private User _user;

        @Before
        public void setUp() throws Exception
        {
            _user = createUser();
            LoginManager.setPassword(_user, "Lk-" + GUID.makeGUID());
            clearCounters();
        }

        @After
        public void clearCounters()
        {
            if (null != _user)
                RESET_REQUESTS_BY_ACCOUNT.remove(_user.getEmail());
            RESET_REQUESTS_BY_ADDRESS.remove(MOCK_REMOTE_ADDRESS);
        }

        @Test
        public void testAccountLimit() throws Exception
        {
            for (int i = 1; i <= MAX_RESET_REQUESTS_PER_ACCOUNT; i++)
                assertTrue("Request " + i + " should issue a new reset link", issuesNewLink(_user));

            assertFalse("Request past the account limit should not issue a reset link", issuesNewLink(_user));
        }

        @Test
        public void testAddressLimit() throws Exception
        {
            for (int i = 0; i < MAX_RESET_REQUESTS_PER_ADDRESS; i++)
                reset(_user.getEmail() + ".missing-" + i);

            for (int i = 0; i < MAX_RESET_REQUESTS_PER_ACCOUNT; i++)
                assertFalse("Request past the address limit should not issue a reset link", issuesNewLink(_user));

            RESET_REQUESTS_BY_ADDRESS.remove(MOCK_REMOTE_ADDRESS);
            assertTrue("Requests the address limit refused shouldn't use up the account's allowance", issuesNewLink(_user));
        }

        // Every response is the generic one, so the stored verification token is the only sign a link went out
        private boolean issuesNewLink(User user) throws Exception
        {
            String before = getVerification(user);
            JSONObject response = reset(user.getEmail());
            assertEquals(response.toString(), GENERIC_RESET_PASSWORD_MESSAGE, response.getString("message"));
            String after = getVerification(user);
            return null != after && !after.equals(before);
        }

        private JSONObject reset(String email) throws Exception
        {
            ActionURL url = new ActionURL(ResetPasswordApiAction.class, ContainerManager.getRoot());
            return new JSONObject(postForm(url, User.guest, Map.of("email", email)).getContentAsString());
        }

        private static @Nullable String getVerification(User user)
        {
            return new TableSelector(CoreSchema.getInstance().getTableInfoLogins(), PageFlowUtil.set("PasswordVerification"),
                new SimpleFilter(FieldKey.fromParts("UserId"), user.getUserId()), null).getObject(String.class);
        }
    }

    // GH Issue 1821: an anonymous change-password request must not confirm a guessed old password, and wrong guesses
    // go through login's limiters and audit
    public static class ChangePasswordTestCase extends AbstractContainerScopingTest
    {
        private static final String WEAK_PASSWORD = "abc";

        private final List<Message> _sentMail = new CopyOnWriteArrayList<>();
        private EmailTransportProvider _previousMailProvider;
        private User _user;
        private String _password;

        @Before
        public void setUp() throws Exception
        {
            allowGuestAccess();
            _previousMailProvider = MailHelper.getActiveProvider();
            MailHelper.setActiveProvider(new CapturingMailProvider(_sentMail));
            _user = createUser();
            _password = newStrongPassword();
            LoginManager.setPassword(_user, _password);
        }

        @After
        public void restoreMailProvider()
        {
            MailHelper.setActiveProvider(_previousMailProvider);
        }

        @Test
        public void testChangeNotifiesUser() throws Exception
        {
            UserManager.updateLogin(_user);
            UserManager.clearUserList();
            _user = UserManager.getUser(_user.getUserId());

            JSONObject response = changePassword(_password, newStrongPassword());
            assertTrue(response.toString(), response.getBoolean("success"));
            assertEquals(List.of(_user.getEmail()), getRecipients());
        }

        @Test
        public void testFirstPasswordSendsNoNotification() throws Exception
        {
            User newUser = createUser();
            String verification = LoginManager.createVerification(newUser, LoginManager.RESET_LINK_TIMEOUT);
            String password = newStrongPassword();
            JSONObject json = json(postForm(new ActionURL(SetPasswordApiAction.class, ContainerManager.getRoot()), User.guest, newPasswordForm(password, Map.of("verification", verification))));
            assertTrue(json.toString(), json.getBoolean("success"));
            assertEquals(List.of(), getRecipients());
        }

        private List<String> getRecipients() throws Exception
        {
            List<String> recipients = new ArrayList<>();
            for (Message m : _sentMail)
                for (Address a : m.getRecipients(Message.RecipientType.TO))
                    recipients.add(((InternetAddress)a).getAddress());
            return recipients;
        }

        private record CapturingMailProvider(List<Message> sent) implements EmailTransportProvider
        {
            @Override public String getName() { return "Test capture"; }
            @Override public String getConfigurationHint() { return ""; }
            @Override public void loadConfiguration() { }
            @Override public boolean isConfigured() { return true; }
            @Override public void send(Message message) { sent.add(message); }
            @Override public Properties getProperties() { return new Properties(); }
        }

        @Test
        public void testRuleErrorDoesNotRevealOldPassword() throws Exception
        {
            JSONObject wrongOld = changePassword("wrong-" + _password, WEAK_PASSWORD);
            JSONObject correctOld = changePassword(_password, WEAK_PASSWORD);

            assertFalse(correctOld.toString(), correctOld.getBoolean("success"));
            assertEquals(wrongOld.toString(), correctOld.toString());
            assertTrue("Password should be unchanged", LoginManager.matchPassword(_password, LoginManager.getPasswordHash(_user)));
        }

        @Test
        public void testWrongOldPasswordIsAudited() throws Exception
        {
            JSONObject response = changePassword("wrong-" + _password, newStrongPassword());
            assertFalse(response.toString(), response.getBoolean("success"));
            assertEquals("Incorrect old password.", response.getString("exception"));

            SimpleFilter filter = new SimpleFilter(FieldKey.fromParts(UserAuditProvider.COLUMN_NAME_USER), _user.getUserId());
            filter.addCondition(FieldKey.fromParts("Comment"), "failed to verify current password", CompareType.CONTAINS);
            assertEquals(1, AuditLogService.get().getAuditEvents(ContainerManager.getRoot(), getAdmin(), UserManager.USER_AUDIT_EVENT, filter, null).size());
        }

        @Test
        public void testPersonalInfoRuleWaitsForOldPassword() throws Exception
        {
            JSONObject response = changePassword("wrong-" + _password, newStrongPassword() + _user.getEmail());
            assertEquals("Incorrect old password.", response.getString("exception"));
        }

        @Test
        public void testCorrectOldPasswordChangesPassword() throws Exception
        {
            String newPassword = newStrongPassword();
            JSONObject response = changePassword(_password, newPassword);
            assertTrue(response.toString(), response.getBoolean("success"));
            assertTrue("Password should be changed", LoginManager.matchPassword(newPassword, LoginManager.getPasswordHash(_user)));
        }

        @Test
        public void testSignedOutRequestCannotNameUser() throws Exception
        {
            ActionURL page = new ActionURL(ChangePasswordAction.class, ContainerManager.getRoot()).addParameter("userId", _user.getUserId());
            MockHttpServletResponse response = get(page, User.guest);
            assertNotEquals(HttpServletResponse.SC_OK, response.getStatus());
            assertFalse("Page should not reveal the email address", response.getContentAsString().contains(_user.getEmail()));

            String newPassword = newStrongPassword();
            response = postForm(new ActionURL(ChangePasswordApiAction.class, ContainerManager.getRoot()), User.guest,
                newPasswordForm(newPassword, Map.of("userId", String.valueOf(_user.getUserId()), "oldPassword", _password)));
            assertStatus(HttpServletResponse.SC_UNAUTHORIZED, response);
            assertTrue("Password should be unchanged", LoginManager.matchPassword(_password, LoginManager.getPasswordHash(_user)));
        }

        @Test
        public void testForcedChangeRunsOffSession() throws Exception
        {
            MockHttpSession session = signInWithWeakPassword();

            MockHttpServletResponse rejected = postForm(new ActionURL(ChangePasswordApiAction.class, ContainerManager.getRoot()), session, newPasswordForm(WEAK_PASSWORD + "d", Map.of()));
            JSONObject rejectedJson = json(rejected);
            assertStatus(HttpServletResponse.SC_BAD_REQUEST, rejected);
            assertFalse(rejectedJson.toString(), rejectedJson.getJSONArray("errors").isEmpty());

            String newPassword = newStrongPassword();
            JSONObject change = json(postForm(new ActionURL(ChangePasswordApiAction.class, ContainerManager.getRoot()), session, newPasswordForm(newPassword, Map.of())));
            assertTrue(change.toString(), change.getBoolean("success"));
            assertTrue("Password should be changed", LoginManager.matchPassword(newPassword, LoginManager.getPasswordHash(_user)));
        }

        @Test
        public void testOnlyNavigatingToLoginRestartsForcedChange() throws Exception
        {
            record Case(@Nullable String fetchMode, int expectedStatus) {}

            for (Case c : List.of(
                new Case(null, HttpServletResponse.SC_UNAUTHORIZED),
                new Case("navigate", HttpServletResponse.SC_UNAUTHORIZED),
                new Case("no-cors", HttpServletResponse.SC_OK)))
            {
                MockHttpSession session = signInWithWeakPassword();
                Map<String, Object> headers = new HashMap<>();
                if (null != c.fetchMode())
                    headers.put("Sec-Fetch-Mode", c.fetchMode());
                get(new ActionURL(LoginAction.class, ContainerManager.getRoot()), session, headers);

                MockHttpServletResponse change = postForm(new ActionURL(ChangePasswordApiAction.class, ContainerManager.getRoot()), session, newPasswordForm(newStrongPassword(), Map.of()));
                assertEquals("Sec-Fetch-Mode: " + c.fetchMode(), c.expectedStatus(), change.getStatus());
            }
        }

        @Test
        public void testForcedChangeIgnoredForOtherSignedInUser() throws Exception
        {
            ActionURL changeUrl = new ActionURL(ChangePasswordApiAction.class, ContainerManager.getRoot());
            User signedInUser = createUser();
            String signedInPassword = newStrongPassword();
            LoginManager.setPassword(signedInUser, signedInPassword);
            MockHttpSession session = signInWithWeakPassword(signedInUser);

            String newPassword = newStrongPassword();
            MockHttpServletResponse noOldPassword = postForm(changeUrl, signedInUser, session, newPasswordForm(newPassword, Map.of()));
            assertStatus(HttpServletResponse.SC_BAD_REQUEST, noOldPassword);

            JSONObject change = json(postForm(changeUrl, signedInUser, session, newPasswordForm(newPassword, Map.of("oldPassword", signedInPassword))));
            assertTrue(change.toString(), change.getBoolean("success"));
            assertTrue("Signed-in user's password should be changed", LoginManager.matchPassword(newPassword, LoginManager.getPasswordHash(signedInUser)));
            assertTrue("Other user's password should be unchanged", LoginManager.matchPassword(WEAK_PASSWORD, LoginManager.getPasswordHash(_user)));
        }

        @Test
        public void testForcedChangeAppliesToSameSignedInUser() throws Exception
        {
            MockHttpSession session = signInWithWeakPassword(_user);

            String newPassword = newStrongPassword();
            JSONObject change = json(postForm(new ActionURL(ChangePasswordApiAction.class, ContainerManager.getRoot()), _user, session, newPasswordForm(newPassword, Map.of())));
            assertTrue(change.toString(), change.getBoolean("success"));
            assertTrue("Password should be changed", LoginManager.matchPassword(newPassword, LoginManager.getPasswordHash(_user)));
        }

        private MockHttpSession signInWithWeakPassword() throws Exception
        {
            return signInWithWeakPassword(User.guest);
        }

        // Signs in as _user with a password too weak for the rule, in a session that already belongs to sessionUser, leaving a pending forced change in the returned session
        private MockHttpSession signInWithWeakPassword(User sessionUser) throws Exception
        {
            LoginManager.setPassword(_user, WEAK_PASSWORD);
            MockHttpSession session = new MockHttpSession();
            if (!sessionUser.isGuest())
                session.setAttribute(SecurityManager.USER_ID_KEY, sessionUser.getUserId());

            JSONObject login = json(postForm(new ActionURL(LoginApiAction.class, ContainerManager.getRoot()), sessionUser, session, Map.of("email", _user.getEmail(), "password", WEAK_PASSWORD)));
            assertFalse(login.toString(), login.getBoolean("success"));
            assertEquals(login.toString(), PageFlowUtil.urlProvider(LoginUrls.class).getChangePasswordURL(ContainerManager.getRoot(), null).getURIString(), login.getString(ActionURL.Param.returnUrl.name()));
            String expectedMessage = sessionUser.isGuest() || sessionUser.equals(_user) ? new PrimaryAuthenticationResult(AuthenticationStatus.Complexity).getStatusErrorMessage(DisplayLocation.WebUI) : null;
            assertEquals(expectedMessage, login.optString("message", null));
            return session;
        }

        private static JSONObject json(MockHttpServletResponse response) throws Exception
        {
            return new JSONObject(response.getContentAsString());
        }

        private static Map<String, String> newPasswordForm(String newPassword, Map<String, String> otherFields)
        {
            Map<String, String> form = new HashMap<>(otherFields);
            form.put(PASSWORD1_TEXT_FIELD_NAME, newPassword);
            form.put(PASSWORD2_TEXT_FIELD_NAME, newPassword);
            return form;
        }

        private JSONObject changePassword(String oldPassword, String newPassword) throws Exception
        {
            ActionURL url = new ActionURL(ChangePasswordApiAction.class, ContainerManager.getRoot());
            MockHttpServletResponse response = postForm(url, _user, newPasswordForm(newPassword, Map.of("oldPassword", oldPassword)));
            JSONObject json = json(response);
            assertEquals(json.toString(), json.getBoolean("success") ? HttpServletResponse.SC_OK : HttpServletResponse.SC_BAD_REQUEST, response.getStatus());
            return json;
        }

        private static String newStrongPassword()
        {
            return "Lk-" + GUID.makeGUID();
        }
    }
}
