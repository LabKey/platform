/*
 * Copyright (c) 2015-2026 LabKey Corporation
 *
 * Licensed under the Apache License, Version 2.0: http://www.apache.org/licenses/LICENSE-2.0
 */
(function ($)
{
// bind triggers, page init, etc
    function onReady() {
        // on document ready
        $('.register-btn').click(registerUser);
        // Enter submits the form natively, which would reload the page
        $('form[name="register"]').submit(function (e) {
            e.preventDefault();
            registerUser();
        });
        $('#reload').click(function (e) {
            e.preventDefault();
            reloadKaptcha();
        });
    }

    // The server issues new text only for a query string it has not just served.
    function reloadKaptcha() {
        $('#kaptcha-img').attr('src', LABKEY.contextPath + '/kaptcha.jpg?ts=' + Date.now());
    }

    function registerUser() {
        var email = document.getElementById('email').value;
        LABKEY.Ajax.request({
            url: LABKEY.ActionURL.buildURL('login', 'registerUser.api', this.containerPath),
            method: 'POST',
            params: {
                email: email,
                emailConfirmation: document.getElementById('emailConfirmation').value,
                returnUrl: LABKEY.ActionURL.getParameter("returnUrl"),
                skipProfile: LABKEY.ActionURL.getParameter("skipProfile") || 0,
                'X-LABKEY-CSRF': document.getElementById('X-LABKEY-CSRF'),
                kaptchaText: document.getElementById('kaptchaText').value
            },
            success: LABKEY.Utils.getCallbackWrapper(function (response) {
                if (response.email)
                {
                    document.getElementById('errors').innerHTML = "";
                    document.getElementById('registration-content').innerHTML =
                            "<p>Thank you for signing up! A verification email has been sent to " +
                            "<b>" + LABKEY.Utils.encodeHtml(response.email) + "</b>" + ".</p>" +
                            "<p>Please check your inbox to confirm your email address and complete your account setup.</p>";
                }
                else
                {
                    document.getElementById('errors').innerHTML = "Unknown error in creating account or sending email.  Please contact your administrator.";
                    reloadKaptcha();
                    $('#kaptchaText').val('');
                }
            }, this),
            failure: LABKEY.Utils.getCallbackWrapper(function (response) {
                if(document.getElementById('errors') && response && response.exception) {
                    document.getElementById('errors').innerHTML = response.exception;
                }
                reloadKaptcha();
                $('#kaptchaText').val('');
            }, this)
        });
    }

    $(onReady);
})(jQuery);