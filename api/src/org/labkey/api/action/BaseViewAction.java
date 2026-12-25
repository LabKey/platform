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

package org.labkey.api.action;

import jakarta.servlet.ServletRequest;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.apache.commons.beanutils.ConversionException;
import org.apache.commons.beanutils.ConvertUtils;
import org.apache.commons.beanutils.DynaBean;
import org.apache.commons.beanutils.PropertyUtils;
import org.apache.commons.lang3.StringUtils;
import org.apache.logging.log4j.Logger;
import org.jetbrains.annotations.NotNull;
import org.junit.Assert;
import org.junit.Test;
import org.labkey.api.attachments.AttachmentFile;
import org.labkey.api.attachments.SpringAttachmentFile;
import org.labkey.api.audit.TransactionAuditProvider;
import org.labkey.api.data.Container;
import org.labkey.api.data.ConvertHelper;
import org.labkey.api.data.ObjectFactory;
import org.labkey.api.security.User;
import org.labkey.api.util.HelpTopic;
import org.labkey.api.util.HttpUtil;
import org.labkey.api.util.PageFlowUtil;
import org.labkey.api.util.logging.LogHelper;
import org.labkey.api.view.HttpView;
import org.labkey.api.view.TransactionViewForm;
import org.labkey.api.view.ViewContext;
import org.labkey.api.view.template.PageConfig;
import org.labkey.api.writer.ContainerUser;
import org.springframework.beans.AbstractPropertyAccessor;
import org.springframework.beans.BeanUtils;
import org.springframework.beans.BeanWrapper;
import org.springframework.beans.BeansException;
import org.springframework.beans.InvalidPropertyException;
import org.springframework.beans.InvalidPropertyPathException;
import org.springframework.beans.MutablePropertyValues;
import org.springframework.beans.NotReadablePropertyException;
import org.springframework.beans.NotWritablePropertyException;
import org.springframework.beans.PropertyAccessException;
import org.springframework.beans.PropertyValue;
import org.springframework.beans.PropertyValues;
import org.springframework.beans.TypeMismatchException;
import org.springframework.core.MethodParameter;
import org.springframework.core.convert.TypeDescriptor;
import org.springframework.lang.Nullable;
import org.springframework.util.PatternMatchUtils;
import org.springframework.validation.BeanPropertyBindingResult;
import org.springframework.validation.BindException;
import org.springframework.validation.BindingErrorProcessor;
import org.springframework.validation.BindingResult;
import org.springframework.validation.FieldError;
import org.springframework.validation.ObjectError;
import org.springframework.validation.Validator;
import org.springframework.web.bind.ServletRequestDataBinder;
import org.springframework.web.bind.ServletRequestParameterPropertyValues;
import org.springframework.web.multipart.MultipartFile;
import org.springframework.web.servlet.ModelAndView;

import java.beans.PropertyDescriptor;
import java.lang.reflect.Method;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Predicate;
import java.util.stream.Collectors;

import static org.labkey.api.action.SpringActionController.ERROR_MSG;

public abstract class BaseViewAction<FORM> extends PermissionCheckableAction implements Validator, HasPageConfig, ContainerUser
{
    protected static final Logger logger = LogHelper.getLogger(BaseViewAction.class, "BaseViewAction");

    private PageConfig _pageConfig = null;
    private PropertyValues _pvs;
    private boolean _robot = false;  // Is this request from GoogleBot or some other crawler?
    private boolean _debug = false;

    protected boolean _print = false;
    protected Class<?> _commandClass;
    protected String _commandName = "form";

    protected BaseViewAction()
    {
        String methodName = getCommandClassMethodName();

        if (null == methodName)
            return;

        // inspect the action's *public* methods to determine form class
        Class<?> typeBest = null;
        for (Method m : this.getClass().getMethods())
        {
            if (methodName.equals(m.getName()))
            {
                Class<?>[] types = m.getParameterTypes();
                if (types.length < 1)
                    continue;
                Class<?> typeCurrent = types[0];
                assert null == _commandClass || typeCurrent.equals(_commandClass);

                // Using templated classes to extend a base action can lead to multiple
                // versions of a method with acceptable types, so take the most extended
                // type we can find.
                if (typeBest == null || typeBest.isAssignableFrom(typeCurrent))
                    typeBest = typeCurrent;
            }
        }
        if (typeBest != null)
            setCommandClass(typeBest);
    }

    protected abstract String getCommandClassMethodName();

    protected BaseViewAction(@NotNull Class<? extends FORM> commandClass)
    {
        setCommandClass(commandClass);
    }

    public void setProperties(PropertyValues pvs)
    {
        _pvs = pvs;
    }

    public void setProperties(Map<?,?> m)
    {
        _pvs = new MutablePropertyValues(m);
    }

    /* Doesn't guarantee non-null, non-empty */
    public Object getProperty(String key, String d)
    {
        PropertyValue pv = _pvs.getPropertyValue(key);
        return pv == null ? d : pv.getValue();
    }

    public Object getProperty(Enum<?> key)
    {
        PropertyValue pv = _pvs.getPropertyValue(key.name());
        return pv == null ? null : pv.getValue();
    }

    public Object getProperty(String key)
    {
        PropertyValue pv = _pvs.getPropertyValue(key);
        return pv == null ? null : pv.getValue();
    }

    public PropertyValues getPropertyValues()
    {
        return _pvs;
    }

    public static PropertyValues getPropertyValuesForFormBinding(PropertyValues pvs, @NotNull Predicate<String> allowBind)
    {
        if (null == pvs)
            return null;
        MutablePropertyValues ret = new MutablePropertyValues();
        for (PropertyValue pv : pvs.getPropertyValues())
        {
            if (allowBind.test(pv.getName()))
                ret.addPropertyValue(pv);
        }
        return ret;
    }

    /// Some characters can be mishandled by the browser in multipart/formdata requests (e.g. doublequote and backslask).
    /// We support an encoding from fields to avoid these characters, see {@link PageFlowUtil#encodeFormName} and {@link PageFlowUtil#decodeFormName}.
    static public class ViewActionParameterPropertyValues extends ServletRequestParameterPropertyValues
    {
        public ViewActionParameterPropertyValues(ServletRequest request) {
            this(request, null, null);
        }

        public ViewActionParameterPropertyValues(ServletRequest request, @Nullable String prefix, @Nullable String prefixSeparator)
        {
            super(request, prefix, prefixSeparator);
            for (int i = 0; i < getPropertyValues().length; i++)
            {
                PropertyValue formDataPropValue = getPropertyValues()[i];
                String propValueName = formDataPropValue.getName();
                String decoded = PageFlowUtil.decodeFormName(propValueName);
                if (!propValueName.equals(decoded))
                    setPropertyValueAt(new PropertyValue(decoded, formDataPropValue.getValue()), i);
            }
        }
    }

    @Override
    public ModelAndView handleRequest(@NotNull HttpServletRequest request, @NotNull HttpServletResponse response) throws Exception
    {
        if (null == getPropertyValues())
            setProperties(new ViewActionParameterPropertyValues(request));
        getViewContext().setBindPropertyValues(getPropertyValues());
        handleSpecialProperties();

        return handleRequest();
    }

    private void handleSpecialProperties()
    {
        _robot = PageFlowUtil.isRobotUserAgent(getViewContext().getRequest().getHeader("User-Agent"));

        // Special flag puts actions in "debug" mode, during which they should log extra information that would be
        // helpful for testing or debugging problems
        if (!_robot && hasStringValue("_debug"))
        {
            _debug = true;
        }

        // SpringActionController.defaultPageConfig() has logic for isPrint, don't need to duplicate here
        _print = PageConfig.Template.Print == HttpView.currentPageConfig().getTemplate();
    }

    private boolean hasStringValue(String propertyName)
    {
        Object o = getProperty(propertyName);
        if (o == null)
        {
            return false;
        }
        if (o instanceof String s)
        {
            return !StringUtils.isBlank(s);
        }
        if (o instanceof String[] strings)
        {
            for (String s : strings)
            {
                if (!StringUtils.isBlank(s))
                {
                    return true;
                }
            }
        }
        return false;
    }

    public abstract ModelAndView handleRequest() throws Exception;

    @Override
    public void setPageConfig(PageConfig page)
    {
        _pageConfig = page;
    }

    @Override
    public Container getContainer()
    {
        return getViewContext().getContainer();
    }

    @Override
    public User getUser()
    {
        return getViewContext().getUser();
    }

    @Override
    public PageConfig getPageConfig()
    {
        return _pageConfig;
    }

    public void setTitle(String title)
    {
        assert null != getPageConfig() : "action not initialized property";
        getPageConfig().setTitle(title);
    }

    public void setHelpTopic(String topicName)
    {
        setHelpTopic(new HelpTopic(topicName));
    }

    public void setHelpTopic(HelpTopic topic)
    {
        assert null != getPageConfig() : "action not initialized properly";
        getPageConfig().setHelpTopic(topic);
    }

    protected Object newInstance(Class<?> c)
    {
        try
        {
            return c == null ? null : c.getConstructor().newInstance();
        }
        catch (Exception x)
        {
            if (x instanceof RuntimeException)
                throw ((RuntimeException)x);
            else
                throw new RuntimeException(x);
        }
    }

    protected @NotNull FORM getCommand(HttpServletRequest request) throws Exception
    {
        FORM command = (FORM) createCommand();

        if (command instanceof HasViewContext)
            ((HasViewContext)command).setViewContext(getViewContext());

        return command;
    }

    protected @NotNull FORM getCommand() throws Exception
    {
        return getCommand(getViewContext().getRequest());
    }

    //
    // PARAMETER BINDING
    //
    // don't assume parameters always come from a request, use PropertyValues interface
    //

    public @NotNull BindException defaultBindParameters(FORM form, PropertyValues params)
    {
        return defaultBindParameters(form, getCommandName(), params);
    }

    /**
     * Bind request parameters to the action's command class, dispatching to record binding when that class is a Java
     * record. Records are immutable (no setters), so instead of instantiating the form and populating it via Spring data
     * binding we collect the property values into a map and construct the record via its {@link ObjectFactory}. Callers
     * that previously invoked {@code defaultBindParameters(getCommand(), params)} directly should prefer this method so
     * they transparently gain record support.
     */
    public @NotNull BindException defaultBindParameters(PropertyValues params) throws Exception
    {
        Class<?> commandClass = getCommandClass();
        return commandClass.isRecord() ? bindParametersToRecord(commandClass, params, getCommandName()) : defaultBindParameters(getCommand(), params);
    }

    // Simple binding for Java records: provides binding errors for missing primitive parameters and type conversions
    // failures. Currently, no support for array or list parameter types.
    public static <R> BindException bindParametersToRecord(Class<R> recordClass, PropertyValues pvs, String commandName)
    {
        // Note: We don't support record-based forms implementing HasAllowBindParameter since we must populate all
        // properties at record construction time and therefore can't invoke allowBindParameter() prior to that.
        PropertyValues m = getPropertyValuesForFormBinding(pvs, HasAllowBindParameter.getDefaultPredicate());
        ObjectFactory<R> factory = ObjectFactory.Registry.getFactory(recordClass);
        Map<String, Object> map = m.stream()
            .filter(pv -> pv.getValue() != null)
            .collect(Collectors.toMap(PropertyValue::getName, PropertyValue::getValue));
        BindException errors;
        try
        {
            R record = factory.fromMap(map);
            errors = new NullSafeBindException(record, commandName);
        }
        catch (IllegalArgumentException | ConversionException e)
        {
            // Missing primitive parameter or type conversion error. We have no instance to bind to, so report a global
            // error with details.
            errors = new NullSafeBindException(new Object(), commandName);
            errors.reject(ERROR_MSG, e.getMessage());
        }
        return errors;
    }

    public static @NotNull BindException defaultBindParameters(Object form, String commandName, PropertyValues params)
    {
        /* check for do-it-myself forms */
        if (form instanceof HasBindParameters)
        {
            return ((HasBindParameters)form).bindParameters(params);
        }
        
        if (form instanceof DynaBean)
        {
            return simpleBindParameters(form, commandName, params);
        }
        else
        {
            return springBindParameters(form, commandName, params);
        }
    }

    private static final String[] DISALLOWED_FIELD_PATTERNS = {"class.*", "*.class.*"};

    public static @NotNull BindException springBindParameters(Object command, String commandName, PropertyValues params)
    {
        ServletRequestDataBinder binder = new ServletRequestDataBinder(command, commandName)
        {
            @Override
            protected boolean isAllowed(@NotNull String field)
            {
                return !PatternMatchUtils.simpleMatchIgnoreCase(DISALLOWED_FIELD_PATTERNS, field) && super.isAllowed(field);
            }
        };

        ConvertHelper.getPropertyEditorRegistrar().registerCustomEditors(binder);
        BindingErrorProcessor defaultBEP = binder.getBindingErrorProcessor();
        binder.setBindingErrorProcessor(getBindingErrorProcessor(defaultBEP));
        binder.setFieldMarkerPrefix(SpringActionController.FIELD_MARKER);
        try
        {
            // most paths probably called getPropertyValuesForFormBinding() already, but this is a public static method, so call it again
            Predicate<String> allow = command instanceof HasAllowBindParameter allowBP ? allowBP.allowBindParameter() : HasAllowBindParameter.getDefaultPredicate();
            binder.bind(getPropertyValuesForFormBinding(params, allow));
            BindException errors = new NullSafeBindException(binder.getBindingResult());
            return errors;
        }
        catch (InvalidPropertyException x)
        {
            // Maybe we should propagate exception and return SC_BAD_REQUEST (in ExceptionUtil.handleException())
            // most POST handlers check errors.hasErrors(), but not all GET handlers do
            BindException errors = new BindException(command, commandName);
            errors.reject(ERROR_MSG, "Error binding property: " + x.getPropertyName());
            return errors;
        }
        catch (NumberFormatException x)
        {
            // Malformed array parameter throws this exception, unfortunately. Just reject the request. #21931
            BindException errors = new BindException(command, commandName);
            errors.reject(ERROR_MSG, "Error binding array property; invalid array index (" + x.getMessage() + ")");
            return errors;
        }
        catch (NegativeArraySizeException x)
        {
            // Another malformed array parameter throws this exception. #23929
            BindException errors = new BindException(command, commandName);
            errors.reject(ERROR_MSG, "Error binding array property; negative array size (" + x.getMessage() + ")");
            return errors;
        }
        // IllegalStateException: Spring can't create a default value for an indexed parameter like "returnUrl[$eq]"
        // InvalidPropertyPathException: more nested levels than WebDataBinder allows, like "thread.a.b.c.d.e.f"
        catch (IllegalArgumentException | IllegalStateException | InvalidPropertyPathException x)
        {
            // General bean binding problem. #23929
            BindException errors = new BindException(command, commandName);
            errors.reject(ERROR_MSG, "Error binding property; (" + x.getMessage() + ")");
            return errors;
        }
    }


    static BindingErrorProcessor getBindingErrorProcessor(final BindingErrorProcessor defaultBEP)
    {
        return new BindingErrorProcessor()
        {
            @Override
            public void processMissingFieldError(@NotNull String missingField, @NotNull BindingResult bindingResult)
            {
                defaultBEP.processMissingFieldError(missingField, bindingResult);
            }

            @Override
            public void processPropertyAccessException(@NotNull PropertyAccessException ex, @NotNull BindingResult bindingResult)
            {
                Object newValue = ex.getPropertyChangeEvent().getNewValue();
                if (newValue instanceof String)
                    newValue = StringUtils.trimToNull((String)newValue);

                // convert NULL conversion errors to required errors
                if (null == newValue)
                    defaultBEP.processMissingFieldError(ex.getPropertyChangeEvent().getPropertyName(), bindingResult);
                else
                    defaultBEP.processPropertyAccessException(ex, bindingResult);
            }
        };
    }


    /*
     * This binder doesn't have much to offer over the standard spring data binding except that it will
     * handle DynaBeans.
     */
    public static @NotNull BindException simpleBindParameters(Object command, String commandName, PropertyValues params)
    {
        Predicate<String> allow = command instanceof HasAllowBindParameter allowBP ? allowBP.allowBindParameter() : HasAllowBindParameter.getDefaultPredicate();

        BindException errors = new NullSafeBindException(command, "Form");

        // unfortunately ObjectFactory and BeanObjectFactory are not good about reporting errors
        // do this by hand
        for (PropertyValue pv : params.getPropertyValues())
        {
            String propertyName = pv.getName();
            Object value = pv.getValue();
            if (!allow.test(propertyName))
                continue;

            try
            {
                Object converted = value;
                Class<?> propClass = PropertyUtils.getPropertyType(command, propertyName);
                if (null == propClass)
                    continue;
                if (value == null)
                {
                    /*  */
                }
                else if (propClass.isPrimitive())
                {
                    converted = ConvertUtils.convert(String.valueOf(value), propClass);
                }
                else if (propClass.isArray())
                {
                    if (value instanceof Collection)
                        value = ((Collection) value).toArray(new String[0]);
                    else if (!value.getClass().isArray())
                        value = new String[] {String.valueOf(value)};
                    converted = ConvertUtils.convert((String[])value, propClass);
                }
                PropertyUtils.setProperty(command, propertyName, converted);
            }
            catch (ConversionException x)
            {
                errors.addError(new FieldError(commandName, propertyName, value, true, new String[] {"ConversionError", "typeMismatch"}, null, "Could not convert to value: " + value));
            }
            catch (Exception x)
            {
                errors.addError(new ObjectError(commandName, new String[]{"Error"}, new Object[] {value}, x.getMessage()));
                logger.error("unexpected error", x);
            }
        }
        return errors;
    }

    @Override
    public boolean supports(@NotNull Class clazz)
    {
        return getCommandClass().isAssignableFrom(clazz);
    }

    public Map<TransactionAuditProvider.TransactionDetail, Object> getTransactionAuditDetails()
    {
        return getTransactionAuditDetails(getViewContext());
    }

    public Map<TransactionAuditProvider.TransactionDetail, Object> getTransactionAuditDetails(TransactionViewForm form)
    {
        Map<TransactionAuditProvider.TransactionDetail, Object> transactionAuditDetails = getTransactionAuditDetails();
        if (form.getRequestSource() != null)
            transactionAuditDetails.put(TransactionAuditProvider.TransactionDetail.RequestSource, form.getRequestSource());
        if (form.getEditMethod() != null)
            transactionAuditDetails.put(TransactionAuditProvider.TransactionDetail.EditMethod, form.getEditMethod());
        return getTransactionAuditDetails(getViewContext());
    }

    public static Map<TransactionAuditProvider.TransactionDetail, Object> getTransactionAuditDetails(ViewContext viewContext)
    {
        Map<TransactionAuditProvider.TransactionDetail, Object> map = new HashMap<>();
        map.put(TransactionAuditProvider.TransactionDetail.Action, viewContext.getActionURL().getController() + "-" + viewContext.getActionURL().getAction());
        String clientLibrary = HttpUtil.getClientLibrary(viewContext.getRequest());
        if (null != clientLibrary)
            map.put(TransactionAuditProvider.TransactionDetail.ClientLibrary, clientLibrary);
        else
        {
            String productName = HttpUtil.getProductNameFromReferer(viewContext.getRequest()); // app
            if (null != productName)
                map.put(TransactionAuditProvider.TransactionDetail.Product, productName);
            else // LKS
            {
                String refererRelativeURL = HttpUtil.getRefererRelativeURL(viewContext.getRequest());
                map.put(TransactionAuditProvider.TransactionDetail.RequestSource, refererRelativeURL);
            }
        }
        return map;
    }

    /* for TableViewForm, uses BeanUtils to work with DynaBeans */
    static public class BeanUtilsPropertyBindingResult extends BeanPropertyBindingResult
    {
        public BeanUtilsPropertyBindingResult(Object target, String objectName)
        {
            super(target, objectName);
        }

        @Override
        protected @NotNull BeanWrapper createBeanWrapper()
        {
            return new BeanUtilsWrapperImpl((DynaBean)getTarget());
        }
    }

    static public class BeanUtilsWrapperImpl extends AbstractPropertyAccessor implements BeanWrapper
    {
        private Object object;
        private boolean autoGrowNestedPaths = false;
        private int autoGrowCollectionLimit = 0;

        public BeanUtilsWrapperImpl()
        {
            // registerDefaultEditors();
        }
        
        public BeanUtilsWrapperImpl(DynaBean target)
        {
            this();
            object = target;
        }

        @Override
        public Object getPropertyValue(@NotNull String propertyName) throws BeansException
        {
            try
            {
                return PropertyUtils.getProperty(object, propertyName);
            }
            catch (Exception e)
            {
                throw new NotReadablePropertyException(object.getClass(), propertyName);
            }
        }

        @Override
        public void setPropertyValue(@NotNull String propertyName, Object value) throws BeansException
        {
            try
            {
                PropertyUtils.setProperty(object, propertyName, value);
            }
            catch (Exception e)
            {
                throw new NotWritablePropertyException(object.getClass(), propertyName);
            }
        }

        @Override
        public boolean isReadableProperty(@NotNull String propertyName)
        {
            return true;
        }

        @Override
        public boolean isWritableProperty(@NotNull String propertyName)
        {
            return true;
        }

        @Override
        public TypeDescriptor getPropertyTypeDescriptor(@NotNull String s) throws BeansException
        {
            return null;
        }

        public void setWrappedInstance(Object obj)
        {
            object = obj;
        }

        @Override
        public @NotNull Object getWrappedInstance()
        {
            return object;
        }

        @Override
        public @NotNull Class<?> getWrappedClass()
        {
            return object.getClass();
        }

        @Override
        public PropertyDescriptor @NotNull [] getPropertyDescriptors()
        {
            throw new UnsupportedOperationException();
        }

        @Override
        public @NotNull PropertyDescriptor getPropertyDescriptor(@NotNull String propertyName) throws BeansException
        {
            throw new UnsupportedOperationException();
        }

        @Override
        public void setAutoGrowNestedPaths(boolean b)
        {
            this.autoGrowNestedPaths = b;
        }

        @Override
        public boolean isAutoGrowNestedPaths()
        {
            return this.autoGrowNestedPaths;
        }

        @Override
        public void setAutoGrowCollectionLimit(int i)
        {
            this.autoGrowCollectionLimit = i;
        }

        @Override
        public int getAutoGrowCollectionLimit()
        {
            return this.autoGrowCollectionLimit;
        }

        @Override
        public <T> T convertIfNecessary(Object value, Class<T> requiredType) throws TypeMismatchException
        {
            if (value == null)
                return null;
            return (T)ConvertUtils.convert(String.valueOf(value), requiredType);
        }

        @Override
        public <T> T convertIfNecessary(Object value, Class<T> requiredType, MethodParameter methodParam) throws TypeMismatchException
        {
            return convertIfNecessary(value, requiredType);
        }
    }

    /**
     * @return a map from form element name to uploaded files
     */
    protected Map<String, MultipartFile> getFileMap()
    {
        return PageFlowUtil.getFileMap(getViewContext().getRequest());
    }

    protected List<AttachmentFile> getAttachmentFileList()
    {
        return SpringAttachmentFile.createList(getFileMap());
    }

    public boolean isRobot()
    {
        return _robot;
    }

    public boolean isPrint()
    {
        return _print;
    }

    public boolean isDebug()
    {
        return _debug;
    }

    public @NotNull Class<?> getCommandClass()
    {
        if (null == _commandClass)
            throw new IllegalStateException("NULL _commandClass in " + getClass().getName());
        return _commandClass;
    }

    public void setCommandClass(@NotNull Class<?> commandClass)
    {
        _commandClass = commandClass;
    }

    protected final @NotNull Object createCommand()
    {
        return BeanUtils.instantiateClass(getCommandClass());
    }

    public void setCommandName(String commandName)
    {
        _commandName = commandName;
    }

    public String getCommandName()
    {
        return _commandName;
    }

    public static class TestCase extends Assert
    {
        public static class NestedBean
        {
            private String _value;

            public String getValue()
            {
                return _value;
            }

            public void setValue(String value)
            {
                _value = value;
            }
        }

        // Opts into dotted parameter names; the default predicate would drop them before the binder sees them
        public static class TestForm implements HasAllowBindParameter
        {
            private String _name;
            private final NestedBean _nested = new NestedBean();

            public String getName()
            {
                return _name;
            }

            public void setName(String name)
            {
                _name = name;
            }

            public NestedBean getNested()
            {
                return _nested;
            }

            @Override
            public Predicate<String> allowBindParameter()
            {
                return _ -> true;
            }
        }

        private record Case(String field, boolean allowed) {}

        @Test
        public void testDisallowedFields()
        {
            for (Case c : List.of(
                new Case("name", true),
                new Case("nested.value", true),
                new Case("class.name", false),
                new Case("Class.name", false),
                new Case("CLASS.name", false),
                new Case("nested.class.name", false),
                new Case("nested.Class.name", false)))
            {
                TestForm form = new TestForm();
                MutablePropertyValues params = new MutablePropertyValues();
                params.addPropertyValue(c.field(), "x");
                BindException errors = springBindParameters(form, "form", params);

                assertFalse(c.field(), errors.hasErrors());
                assertEquals(c.field(), !c.allowed(), List.of(errors.getSuppressedFields()).contains(c.field()));
                if (c.allowed())
                    assertEquals(c.field(), "x", c.field().equals("name") ? form.getName() : form.getNested().getValue());
            }
        }

        @Test
        public void testIndexedSimpleProperty()
        {
            TestForm form = new TestForm();
            MutablePropertyValues params = new MutablePropertyValues();
            params.addPropertyValue("name[$eq]", "x");
            assertTrue(springBindParameters(form, "form", params).hasErrors());
        }

        @Test
        public void testNestedPathDepth()
        {
            assertFalse("Unknown property within the limit should be ignored", bindNested("nested.a.b.c.d.e").hasErrors());
            assertTrue("Path beyond the limit should be a binding error", bindNested("nested.a.b.c.d.e.f").hasErrors());
        }

        private BindException bindNested(String path)
        {
            MutablePropertyValues params = new MutablePropertyValues();
            params.addPropertyValue(path, "x");
            return springBindParameters(new TestForm(), "form", params);
        }
    }
}
