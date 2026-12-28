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

package org.labkey.api.exp;

import org.apache.commons.beanutils.ConversionException;
import org.apache.commons.beanutils.ConvertUtils;
import org.apache.poi.ss.usermodel.Cell;
import org.apache.poi.ss.usermodel.CellType;
import org.fhcrc.cpas.exp.xml.SimpleTypeNames;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;
import org.junit.Assert;
import org.junit.Test;
import org.labkey.api.attachments.AttachmentFile;
import org.labkey.api.collections.CaseInsensitiveHashMap;
import org.labkey.api.data.JdbcType;
import org.labkey.api.data.MultiChoice;
import org.labkey.api.data.NameGenerator;
import org.labkey.api.data.SimpleConvert;
import org.labkey.api.exp.OntologyManager.PropertyRow;
import org.labkey.api.reader.ExcelFactory;
import org.labkey.api.util.DateUtil;
import org.labkey.vfs.FileLike;

import java.io.File;
import java.math.BigDecimal;
import java.nio.ByteBuffer;
import java.sql.Time;
import java.text.DateFormat;
import java.text.ParseException;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.HashMap;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TimeZone;
import java.util.stream.Collectors;

import static org.labkey.api.util.IntegerUtils.asIntegerElseNull;
import static org.labkey.api.util.IntegerUtils.asLongElseNull;

/**
 * TODO: Add more types? Entity, Lsid, User, ...
 */
public enum PropertyType implements SimpleConvert
{
    BOOLEAN("http://www.w3.org/2001/XMLSchema#boolean", "Boolean", 'f', JdbcType.BOOLEAN, 10, null, CellType.BOOLEAN, Boolean.class, Boolean.TYPE)
    {
        @Override
        protected Object convertExcelValue(Cell cell) throws ConversionException
        {
            return cell.getBooleanCellValue();
        }

        @Override
        public Object convert(Object value) throws ConversionException
        {
            Boolean boolValue = null;
            if (value instanceof Boolean)
                boolValue = (Boolean)value;
            else if (null != value && !"".equals(value))
                boolValue = (Boolean) ConvertUtils.convert(value.toString(), Boolean.class);
            return boolValue;
        }

        @Override
        public SimpleTypeNames.Enum getXmlBeanType()
        {
            return SimpleTypeNames.BOOLEAN;
        }

        @Override
        protected void init(PropertyRow row, Object value)
        {
            Boolean b = (Boolean)value;
            row.floatValue = b == Boolean.TRUE ? 1.0 : 0.0;
        }

        @Override
        protected void setValue(ObjectProperty property, Object value)
        {
            Boolean boolValue = null;
            if (value instanceof Boolean)
                boolValue = (Boolean)value;
            else if (null != value)
                boolValue = (Boolean) ConvertUtils.convert(value.toString(), Boolean.class);
            property.floatValue = boolValue == null ? null : boolValue ? 1.0 : 0.0;
        }

        @Override
        protected Object getValue(ObjectProperty property)
        {
            return property.floatValue == null ? null : property.floatValue.intValue() != 0 ? Boolean.TRUE : Boolean.FALSE;
        }

        @Override
        public Object getPreviewValue(@Nullable String prefix)
        {
            return Boolean.TRUE;
        }
    },
    STRING("http://www.w3.org/2001/XMLSchema#string", "String", 's', JdbcType.VARCHAR, 4000, "text", CellType.STRING, String.class)
    {
        @Override
        protected Object convertExcelValue(Cell cell) throws ConversionException
        {
            return cell.getStringCellValue();
        }

        @Override
        public Object convert(Object value) throws ConversionException
        {
            if (null == value)
                return value;
            if (value instanceof CharSequence cs)
                return cs.isEmpty() ? null : cs.toString();
            return ConvertUtils.convert(value, String.class);
        }

        @Override
        public SimpleTypeNames.Enum getXmlBeanType()
        {
            return SimpleTypeNames.STRING;
        }

        @Override
        protected void init(PropertyRow row, Object value)
        {
            row.stringValue = (String)value;
        }

        @Override
        protected void setValue(ObjectProperty property, Object value)
        {
            property.stringValue = value == null ? null : value.toString();
        }

        @Override
        protected Object getValue(ObjectProperty property)
        {
            return property.getStringValue();
        }

        @Override
        public Object getPreviewValue(@Nullable String prefix)
        {
            return prefix + "Value";
        }
    },
    // NOT an XMLSchema type uri???
    MULTI_LINE("http://www.w3.org/2001/XMLSchema#multiLine", "MultiLine", 's', JdbcType.VARCHAR, 4000, "textarea", CellType.STRING, String.class)
    {
        @Override
        protected Object convertExcelValue(Cell cell) throws ConversionException
        {
            return cell.getStringCellValue();
        }

        @Override
        public Object convert(Object value) throws ConversionException
        {
            return STRING.convert(value);
        }

        @Override
        public SimpleTypeNames.Enum getXmlBeanType()
        {
            return SimpleTypeNames.STRING;
        }

        @Override
        protected void init(PropertyRow row, Object value)
        {
            row.stringValue = (String)value;
        }

        @Override
        protected void setValue(ObjectProperty property, Object value)
        {
            property.stringValue = value == null ? null : value.toString();
        }

        @Override
        protected Object getValue(ObjectProperty property)
        {
            return property.getStringValue();
        }

        @Override
        public Object getPreviewValue(@Nullable String prefix)
        {
            return prefix + "Value";
        }
    },
    MULTI_CHOICE("http://cpas.fhcrc.org/exp/xml#multiChoice", "MultiChoice", '?' /* unsupported in exp.PropertyValues */, JdbcType.ARRAY, 0, "textarea", CellType.STRING, MultiChoice.Array.class)
    {
        @Override
        protected Object convertExcelValue(Cell cell) throws ConversionException
        {
            return ConvertUtils.convert(cell.getStringCellValue(), MultiChoice.Array.class);
        }

        @Override
        public Object convert(Object value) throws ConversionException
        {
            return MultiChoice.Converter.getInstance().convert(MultiChoice.Array.class, value);
        }

        @Override
        public SimpleTypeNames.Enum getXmlBeanType()
        {
            return SimpleTypeNames.STRING;
        }

        @Override
        protected void init(PropertyRow row, Object value)
        {
            throw new UnsupportedOperationException("TODO MultiChoice");
        }

        @Override
        protected void setValue(ObjectProperty property, Object value)
        {
            property.arrayValue = MultiChoice.Converter.getInstance().convert(MultiChoice.Array.class, value);
        }

        @Override
        protected Object getValue(ObjectProperty property)
        {
            return property.arrayValue;
        }

        @Override
        public Object getPreviewValue(@Nullable String prefix)
        {
            return "Option 1, Option 2";
        }
    },
    RESOURCE("http://www.w3.org/2000/01/rdf-schema#Resource", "PropertyURI", 's', JdbcType.VARCHAR, 4000, null, CellType.STRING, Identifiable.class)
    {
        @Override
        protected Object convertExcelValue(Cell cell) throws ConversionException
        {
            return cell.getStringCellValue();
        }

        @Override
        public Object convert(Object value) throws ConversionException
        {
            if (null == value)
                return null;
            if (value instanceof Identifiable)
                return ((Identifiable) value).getLSID();
            else
                return value.toString();
        }

        @Override
        public SimpleTypeNames.Enum getXmlBeanType()
        {
            return SimpleTypeNames.STRING;
        }

        @Override
        protected void init(PropertyRow row, Object value)
        {
            row.stringValue = (String)value;
        }

        @Override
        protected void setValue(ObjectProperty property, Object value)
        {
            if (value instanceof Identifiable)
            {
                property.stringValue = ((Identifiable) value).getLSID();
                property.objectValue = (Identifiable) value;
            }
            else if (null != value)
                property.stringValue = value.toString();
        }

        @Override
        protected Object getValue(ObjectProperty property)
        {
            if (null != property.objectValue)
                return property.objectValue;
            else
                return property.getStringValue();
        }

        @Override
        public Object getPreviewValue(@Nullable String prefix)
        {
            return prefix + "Value";
        }
    },
    INTEGER("http://www.w3.org/2001/XMLSchema#int", "Integer", 'f', JdbcType.INTEGER, 10, null, CellType.NUMERIC, Integer.class, Integer.TYPE, Long.class, Long.TYPE, Short.class, Short.TYPE, Byte.class, Byte.TYPE)
    {
        @Override
        protected Object convertExcelValue(Cell cell) throws ConversionException
        {
            return (int)cell.getNumericCellValue();
        }

        @Override
        public Object convert(Object value) throws ConversionException
        {
            if (null == value)
                return null;
            if (asIntegerElseNull(value) instanceof Integer i)
                return i;
            else
                return ConvertUtils.convert(value.toString(), Integer.class);
        }

        @Override
        public SimpleTypeNames.Enum getXmlBeanType()
        {
            return SimpleTypeNames.INTEGER;
        }

        @Override
        protected void init(PropertyRow row, Object value)
        {
            Number n = (Number) value;
            if (null != n)
                row.floatValue = n.doubleValue();
        }

        @Override
        protected void setValue(ObjectProperty property, Object value)
        {
            if (null == value)
                property.floatValue = null;
            else if (asIntegerElseNull(value) instanceof Integer i)
                property.floatValue = i.doubleValue();
            else
                property.floatValue = (Double) ConvertUtils.convert(value.toString(), Double.class);
        }

        @Override
        protected Object getValue(ObjectProperty property)
        {
            return property.floatValue == null ? null : property.floatValue.intValue();
        }

        @Override
        public Object getPreviewValue(@Nullable String prefix)
        {
            return Integer.valueOf(3);
        }
    },
    BIGINT("http://www.w3.org/2001/XMLSchema#long", "Long", 'f', JdbcType.BIGINT, 10, null, CellType.NUMERIC, Long.class, Long.TYPE)
    {
        @Override
        protected Object convertExcelValue(Cell cell) throws ConversionException
        {
            return (int)cell.getNumericCellValue();
        }

        @Override
        public Object convert(Object value) throws ConversionException
        {
            if (null == value)
                return null;
            if (asLongElseNull(value) instanceof Long l)
                return l;
            else
                return ConvertUtils.convert(value.toString(), Long.class);
        }

        @Override
        public SimpleTypeNames.Enum getXmlBeanType()
        {
            throw new UnsupportedOperationException();
        }

        @Override
        protected void init(PropertyRow row, Object value)
        {
            Number n = (Number) value;
            if (null != n)
                row.floatValue = n.doubleValue();
        }

        @Override
        protected void setValue(ObjectProperty property, Object value)
        {
            if (null == value)
                property.floatValue = null;
            else if (asLongElseNull(value) instanceof Long l)
                property.floatValue = l.doubleValue();
            else
                property.floatValue = (Double) ConvertUtils.convert(value.toString(), Double.class);
        }

        @Override
        protected Object getValue(ObjectProperty property)
        {
            return property.floatValue == null ? null : property.floatValue.longValue();
        }

        @Override
        public Object getPreviewValue(@Nullable String prefix)
        {
            return Integer.valueOf(3);
        }
    },
    // NOT an XMLSchema type uri???
    BINARY("http://www.w3.org/2001/XMLSchema#binary", "Binary", 'f', JdbcType.BINARY, 10, null, CellType.NUMERIC, ByteBuffer.class)
    {
        @Override
        protected Object convertExcelValue(Cell cell) throws ConversionException
        {
            return (int)cell.getNumericCellValue();
        }

        @Override
        public Object convert(Object value) throws ConversionException
        {
            if (null == value)
                return null;
            if (value instanceof ByteBuffer)
                return value;
            else
                return ConvertUtils.convert(value.toString(), ByteBuffer.class);
        }

        @Override
        public SimpleTypeNames.Enum getXmlBeanType()
        {
            throw new UnsupportedOperationException();
        }

        @Override
        protected void init(PropertyRow row, Object value)
        {
            throw new UnsupportedOperationException();
        }

        @Override
        protected void setValue(ObjectProperty property, Object value)
        {
            if (null != value)
                property.floatValue = (Double) ConvertUtils.convert(value.toString(), Double.class);
        }

        @Override
        protected Object getValue(ObjectProperty property)
        {
            throw new UnsupportedOperationException();
        }
    },
    /** Stored as a path to a file on the server's file system */
    FILE_LINK("http://cpas.fhcrc.org/exp/xml#fileLink", "FileLink", 's', JdbcType.VARCHAR, 400, "file", CellType.STRING, File.class)
    {
        @Override
        protected Object convertExcelValue(Cell cell) throws ConversionException
        {
            return cell.getStringCellValue();
        }

        @Override
        public Object convert(Object value) throws ConversionException
        {
            if (null == value)
                return null;
            if (value instanceof File)
                return ((File) value).getPath();
            else
                return String.valueOf(value);
        }

        @Override
        public SimpleTypeNames.Enum getXmlBeanType()
        {
            return SimpleTypeNames.FILE_LINK;
        }

        @Override
        protected void init(PropertyRow row, Object value)
        {
            row.stringValue = (String)value;
        }

        @Override
        protected void setValue(ObjectProperty property, Object value)
        {
            if (value instanceof File f)
                property.stringValue = f.getPath();
            else if (value instanceof FileLike fl)
                property.stringValue = fl.toNioPathForRead().toString();
            else
                property.stringValue = value == null ? null : value.toString();
        }

        @Override
        protected Object getValue(ObjectProperty property)
        {
            String value = property.getStringValue();
            return value == null ? null : new File(value);
        }

        @Override
        public Object getPreviewValue(@Nullable String prefix)
        {
            return prefix + "Value";
        }
    },
    /** Stored in the database as a BLOB using AttachmentService */
    ATTACHMENT("http://www.labkey.org/exp/xml#attachment", "Attachment", 's', JdbcType.VARCHAR, 100, "file", CellType.STRING, File.class)
    {
        @Override
        protected Object convertExcelValue(Cell cell) throws ConversionException
        {
            return cell.getStringCellValue();
        }

        @Override
        public Object convert(Object value) throws ConversionException
        {
            if (null == value)
                return null;
            if (value instanceof File)
                return ((File) value).getPath();
            else
                return String.valueOf(value);
        }

        @Override
        public SimpleTypeNames.Enum getXmlBeanType()
        {
            throw new UnsupportedOperationException();
        }

        @Override
        protected void init(PropertyRow row, Object value)
        {
            row.stringValue = (String)value;
        }

        @Override
        protected void setValue(ObjectProperty property, Object value)
        {
            if (value instanceof AttachmentFile)
            {
                property.stringValue = ((AttachmentFile)value).getFilename();
            }
            else
                property.stringValue = value == null ? null : value.toString();
        }

        @Override
        protected Object getValue(ObjectProperty property)
        {
            return property.getStringValue();
        }

        @Override
        public Object getPreviewValue(@Nullable String prefix)
        {
            return prefix + "Value";
        }
    },
    DATE_TIME("http://www.w3.org/2001/XMLSchema#dateTime", "DateTime", 'd', JdbcType.TIMESTAMP, 100, null, CellType.NUMERIC, Date.class)
    {
        @Override
        protected Object convertExcelValue(Cell cell) throws ConversionException
        {
            Date date = cell.getDateCellValue();
            if (date != null)
            {
                DateFormat format = new SimpleDateFormat("MM/dd/yyyy GG HH:mm:ss.SSS");
                format.setTimeZone(TimeZone.getDefault());
                String s = format.format(date);
                try
                {
                    date = format.parse(s);
                }
                catch (ParseException e)
                {
                    throw new ConversionException(e);
                }
            }
            return date;
        }

        @Override
        public Object convert(Object value) throws ConversionException
        {
            if (null == value)
                return null;
            if (value instanceof Date)
                return value;
            else
            {
                String strVal = value.toString();
                if (DateUtil.isSignedDuration(strVal))
                    strVal = JdbcType.TIMESTAMP.convert(value).toString();
                return ConvertUtils.convert(strVal, java.sql.Timestamp.class);
            }
        }

        @Override
        public SimpleTypeNames.Enum getXmlBeanType()
        {
            return SimpleTypeNames.DATE_TIME;
        }

        @Override
        protected void init(PropertyRow row, Object value)
        {
            row.dateTimeValue = new java.sql.Time(((java.util.Date)value).getTime());
        }

        @Override
        protected void setValue(ObjectProperty property, Object value)
        {
            if (value instanceof Date)
                property.dateTimeValue = (Date) value;
            else if (null != value)
                property.dateTimeValue = (Date) ConvertUtils.convert(value.toString(), Date.class);
        }

        @Override
        protected Object getValue(ObjectProperty property)
        {
            return property.dateTimeValue;
        }


        @Override
        public Object getPreviewValue(@Nullable String prefix)
        {
            return NameGenerator.PREVIEW_DATETIME_VALUE;
        }
    },
    DATE("http://www.w3.org/2001/XMLSchema#date", "Date", 'd', JdbcType.DATE, 100, null, CellType.NUMERIC, Date.class)
    {
        @Override
        protected Object convertExcelValue(Cell cell) throws ConversionException
        {
            return DateUtil.getDateOnly((Date)DATE_TIME.convertExcelValue(cell));
        }

        @Override
        public Object convert(Object value) throws ConversionException
        {
            return DateUtil.getDateOnly((Date)DATE_TIME.convert(value));
        }

        @Override
        public SimpleTypeNames.Enum getXmlBeanType()
        {
            return SimpleTypeNames.DATE_TIME;
        }

        @Override
        protected void init(PropertyRow row, Object value)
        {
            row.dateTimeValue = new java.sql.Date(((java.util.Date)value).getTime());
        }

        @Override
        protected void setValue(ObjectProperty property, Object value)
        {
            if (value instanceof Date)
                property.dateTimeValue = (Date) value;
            else if (null != value)
                property.dateTimeValue = (Date) ConvertUtils.convert(value.toString(), Date.class);
        }

        @Override
        protected Object getValue(ObjectProperty property)
        {
            return property.dateTimeValue;
        }

        @Override
        public Object getPreviewValue(@Nullable String prefix)
        {
            return NameGenerator.PREVIEW_DATE_VALUE;
        }
    },
    TIME("http://www.w3.org/2001/XMLSchema#time", "Time", 'd', JdbcType.TIME, 100, null, CellType.NUMERIC, java.sql.Time.class)
    {
        @Override
        protected Object convertExcelValue(Cell cell) throws ConversionException
        {
            return DateUtil.getTimeOnly((Date)DATE_TIME.convertExcelValue(cell));
        }

        @Override
        public Object convert(Object value) throws ConversionException
        {
            if (null == value)
                return null;

            if (value instanceof Time)
                return value;

            if (value instanceof Date)
                return DateUtil.getTimeOnly((Date) value);

            try
            {
                return ConvertUtils.convert(value, Time.class);
            }
            catch (Exception ignore)
            {
            }

            return DateUtil.getTimeOnly((Date)DATE_TIME.convert(value));
        }

        @Override
        public SimpleTypeNames.Enum getXmlBeanType()
        {
            return SimpleTypeNames.DATE_TIME;
        }

        @Override
        protected void init(PropertyRow row, Object value)
        {
            row.dateTimeValue = new java.sql.Time(((java.util.Date)value).getTime());
        }

        @Override
        protected void setValue(ObjectProperty property, Object value)
        {
            if (value instanceof Time)
                property.dateTimeValue = (Time) value;
            else if (null != value)
                property.dateTimeValue = (Time) ConvertUtils.convert(value.toString(), Time.class);
        }

        @Override
        protected Object getValue(ObjectProperty property)
        {
            return property.dateTimeValue;
        }

        @Override
        public Object getPreviewValue(@Nullable String prefix)
        {
            return NameGenerator.PREVIEW_TIME_VALUE;
        }
    },
    DOUBLE("http://www.w3.org/2001/XMLSchema#double", "Double", 'f', JdbcType.DOUBLE, 20, null, CellType.NUMERIC, Double.class, Double.TYPE, Float.class, Float.TYPE)
    {
        @Override
        protected Object convertExcelValue(Cell cell) throws ConversionException
        {
            return cell.getNumericCellValue();
        }

        @Override
        public Object convert(Object value) throws ConversionException
        {
            if (null == value)
                return null;
            if (value instanceof Double)
                return value;
            else
                return ConvertUtils.convert(String.valueOf(value), Double.class);
        }

        @Override
        public SimpleTypeNames.Enum getXmlBeanType()
        {
            return SimpleTypeNames.DOUBLE;
        }

        @Override
        protected void init(PropertyRow row, Object value)
        {
            Number n = (Number) value;
            if (null != n)
                row.floatValue = n.doubleValue();
        }

        @Override
        protected void setValue(ObjectProperty property, Object value)
        {
            if (value instanceof Double)
                property.floatValue = (Double) value;
            else if (null != value)
                property.floatValue = (Double) ConvertUtils.convert(value.toString(), Double.class);
        }

        @Override
        protected Object getValue(ObjectProperty property)
        {
            return property.floatValue;
        }

        @Override
        public Object getPreviewValue(@Nullable String prefix)
        {
            return 12.34;
        }
    },
    FLOAT("http://www.w3.org/2001/XMLSchema#float", "Float", 'f', JdbcType.REAL, 20, null, CellType.NUMERIC, Float.class, Float.TYPE)
    {
        @Override
        protected Object convertExcelValue(Cell cell) throws ConversionException
        {
            return cell.getNumericCellValue();
        }

        @Override
        public Object convert(Object value) throws ConversionException
        {
            if (null == value)
                return null;
            if (value instanceof Float)
                return value;
            else
                return ConvertUtils.convert(String.valueOf(value), Float.class);
        }

        @Override
        public SimpleTypeNames.Enum getXmlBeanType()
        {
            throw new UnsupportedOperationException();
        }

        @Override
        protected void init(PropertyRow row, Object value)
        {
            Number n = (Number) value;
            if (null != n)
                row.floatValue = n.doubleValue();
        }

        @Override
        protected void setValue(ObjectProperty property, Object value)
        {
            if (value instanceof Double)
                property.floatValue = (Double) value;
            else if (null != value)
                property.floatValue = (Double) ConvertUtils.convert(value.toString(), Double.class);
        }

        @Override
        protected Object getValue(ObjectProperty property)
        {
            return property.floatValue;
        }

        @Override
        public Object getPreviewValue(@Nullable String prefix)
        {
            return 12.34;
        }
    },
    DECIMAL("http://www.w3.org/2001/XMLSchema#decimal", "Decimal", 'f', JdbcType.DECIMAL, 20, null, CellType.NUMERIC, BigDecimal.class)
    {
        @Override
        protected Object convertExcelValue(Cell cell) throws ConversionException
        {
            return cell.getNumericCellValue();
        }

        @Override
        public Object convert(Object value) throws ConversionException
        {
            if (null == value)
                return null;
            if (value instanceof BigDecimal)
                return value;
            else
                return ConvertUtils.convert(String.valueOf(value), BigDecimal.class);
        }

        @Override
        public SimpleTypeNames.Enum getXmlBeanType()
        {
            throw new UnsupportedOperationException();
        }

        @Override
        protected void init(PropertyRow row, Object value)
        {
            Number n = (Number) value;
            if (null != n)
                row.floatValue = n.doubleValue();
        }

        @Override
        protected void setValue(ObjectProperty property, Object value)
        {
            if (null != value)
                property.floatValue = (Double) ConvertUtils.convert(value.toString(), Double.class);
        }

        @Override
        protected Object getValue(ObjectProperty property)
        {
            return property.floatValue;
        }

        @Override
        public Object getPreviewValue(@Nullable String prefix)
        {
            return 12.34;
        }
    },
    XML_TEXT("http://cpas.fhcrc.org/exp/xml#text-xml", "XmlText", 's', JdbcType.LONGVARCHAR, 4000, null, CellType.STRING, null)
    {
        @Override
        protected Object convertExcelValue(Cell cell) throws ConversionException
        {
            return cell.getStringCellValue();
        }

        @Override
        public Object convert(Object value) throws ConversionException
        {
            return STRING.convert(value);
        }

        @Override
        public SimpleTypeNames.Enum getXmlBeanType()
        {
            throw new UnsupportedOperationException();
        }

        @Override
        protected void init(PropertyRow row, Object value)
        {
            throw new UnsupportedOperationException();
        }

        @Override
        protected void setValue(ObjectProperty property, Object value)
        {
            throw new UnsupportedOperationException();
        }

        @Override
        protected Object getValue(ObjectProperty property)
        {
            return property.getStringValue();
        }

        @Override
        public Object getPreviewValue(@Nullable String prefix)
        {
            return prefix + "Value";
        }
    };

    public static final String PARTICIPANT_CONCEPT_URI = "http://cpas.labkey.com/Study#ParticipantId";
    public static final String VISIT_CONCEPT_URI = "http://cpas.labkey.com/Study#VisitId";
    public static final String SAMPLE_CONCEPT_URI = "http://www.labkey.org/exp/xml#sample";
    public static final String CALCULATED_CONCEPT_URI = "http://www.labkey.org/exp/xml#calculated";

    private final String typeURI;
    private final String xarName;
    private final char storageType;
    private final CellType excelCellType;
    private final @NotNull JdbcType jdbcType;
    private final int scale;
    private final String inputType;
    private final Class<?> javaType;
    private final Class<?>[] additionalTypes;

    private static Map<String, PropertyType> uriToProperty;
    private static Map<String, PropertyType> xarToProperty = null;

    PropertyType(String typeURI,
                 String xarName,
                 char storageType,
                 @NotNull JdbcType jdbcType,
                 int scale,
                 String inputType,
                 CellType excelCellType,
                 Class<?> javaType,
                 Class<?>... additionalTypes)
    {
        this.typeURI = typeURI;
        this.xarName = xarName;
        this.storageType = storageType;
        this.jdbcType = jdbcType;
        this.scale = scale;
        this.inputType = inputType;
        this.javaType = javaType;
        this.excelCellType = excelCellType;
        this.additionalTypes = additionalTypes;
    }

    /**
     * The returned Function&lt;Object,Object> should throw ConversionException (undeclared RuntimeException)
     */

    public String getTypeUri()
    {
        return typeURI;
    }

    public String getXmlName()
    {
        return xarName;
    }

    public char getStorageType()
    {
        return storageType;
    }

    @NotNull
    public JdbcType getJdbcType()
    {
        return jdbcType;
    }

    public int getScale()
    {
        return scale;
    }

    @Nullable
    public String getInputType()
    {
        return inputType;
    }

    public Class<?> getJavaType()
    {
        return javaType;
    }

    public String getXarName()
    {
        return xarName;
    }

    @NotNull
    public static PropertyType getFromURI(String concept, String datatype)
    {
        return getFromURI(concept, datatype, RESOURCE);
    }

    @Deprecated // Eliminate this along with PropertyRow? Or at least combine with setValue() below.
    abstract protected void init(PropertyRow row, Object value);
    abstract protected void setValue(ObjectProperty property, Object value);
    abstract protected Object getValue(ObjectProperty property);
    public Object getPreviewValue(@Nullable String prefix)
    {
        return getValue(null);
    }

    static
    {
        Map<String, PropertyType> m = new HashMap<>();

        for (PropertyType t : values())
        {
            String uri = t.getTypeUri();
            m.put(uri, t);
            m.put(t.getXmlName(), t);

            if (uri.startsWith("http://www.w3.org/2001/XMLSchema#") || uri.startsWith("http://www.labkey.org/exp/xml#"))
            {
                String xsdName = uri.substring(uri.indexOf('#') + 1);
                m.put("xsd:" + xsdName, t);
                m.put(xsdName, t);
            }
        }

        uriToProperty = m;
    }

    /** Every RangeURI or ConceptURI that getFromURI() resolves to this type. Short forms (e.g., "xsd:int") are saved as is. */
    public Set<String> getRecognizedURIs()
    {
        return uriToProperty.entrySet().stream()
            .filter(e -> e.getValue() == this)
            .map(Map.Entry::getKey)
            .collect(Collectors.toUnmodifiableSet());
    }

    public static PropertyType getFromURI(@Nullable String concept, String datatype, PropertyType def)
    {
        PropertyType p = uriToProperty.get(concept);

        if (null == p)
        {
            p = uriToProperty.get(datatype);
            if (null == p)
                p = def;
        }

        return p;
    }

    @NotNull
    public static PropertyType getFromXarName(String xarName)
    {
        return getFromXarName(xarName, RESOURCE);
    }

    public static PropertyType getFromXarName(String xarName, PropertyType def)
    {
        if (null == xarToProperty)
        {
            Map<String, PropertyType> m = new CaseInsensitiveHashMap<>();
            for (PropertyType t : values())
            {
                m.put(t.getXmlName(), t);
            }
            xarToProperty = m;
        }

        PropertyType p = xarToProperty.get(xarName);

        return null == p ? def : p;
    }

    public static PropertyType getFromClass(Class<?> clazz)
    {
        if (clazz == BigDecimal.class)
            clazz = Double.class;

        for (PropertyType t : values())
        {
            if (t.javaType == null)
                continue;
            if (t.javaType.isAssignableFrom(clazz))
                return t;
        }

        // after trying the primary types, we then try any additional types:
        for (PropertyType t : values())
        {
            if (t.additionalTypes == null || t.additionalTypes.length == 0)
                continue;
            for (Class<?> type : t.additionalTypes)
            {
                if (type.isAssignableFrom(clazz))
                    return t;
            }
        }
        return PropertyType.STRING;
    }

    @NotNull
    public static PropertyType getFromJdbcType(JdbcType jdbcType)
    {
        return Objects.requireNonNull(getFromJdbcType(jdbcType, true));
    }

    @Nullable
    public static PropertyType getFromJdbcType(JdbcType jdbcType, boolean throwIfNotFound)
    {
        for (PropertyType t : values())
        {
            if (t.jdbcType.equals(jdbcType))
                return t;
        }
        if (jdbcType == JdbcType.SMALLINT || jdbcType == JdbcType.TINYINT)
            return INTEGER;
        if (throwIfNotFound)
            throw new IllegalArgumentException("No such JdbcType mapping: " + (null != jdbcType ? jdbcType.getClass().toString() : "null"));
        else
            return null;
    }

    @Nullable
    public static PropertyType getFromJdbcTypeName(String typeName)
    {
        for (PropertyType t : values())
        {
            if (typeName.equalsIgnoreCase(t.jdbcType.name()))
                return t;
        }
        return null;
    }

    public abstract SimpleTypeNames.Enum getXmlBeanType();

    protected abstract Object convertExcelValue(Cell cell) throws ConversionException;

    public static Object getFromExcelCell(Cell cell) throws ConversionException
    {
        if (ExcelFactory.isCellNumeric(cell))
        {
            // Ugly, the POI implementation doesn't expose an explicit date type
            if (org.apache.poi.ss.usermodel.DateUtil.isCellDateFormatted(cell))
                return DATE_TIME.convertExcelValue(cell);
            else
                // special handling for the "number type": prefer double.
                // Without this, we'd default to integer
                return DOUBLE.convertExcelValue(cell);
        }

        for (PropertyType t : values())
        {
            if (t.excelCellType == cell.getCellType())
                return t.convertExcelValue(cell);
        }
        return ExcelFactory.getCellStringValue(cell);
    }

    public String getValueTypeColumn()
    {
        return switch (this.getStorageType())
        {
            case 's' -> "stringValue";
            case 'd' -> "dateTimeValue";
            case 'f' -> "floatValue";
            default -> throw new IllegalArgumentException("Unknown property type: " + this);
        };
    }

    public static class TestCase extends Assert
    {
        @Test
        public void testSmallIntegerClasses()
        {
            assertEquals(INTEGER, getFromClass(Short.class));
            assertEquals(INTEGER, getFromClass(Short.TYPE));
            assertEquals(INTEGER, getFromClass(Byte.class));
            assertEquals(INTEGER, getFromClass(Byte.TYPE));
            assertEquals(INTEGER, getFromClass(Integer.class));
            assertEquals(BIGINT, getFromClass(Long.class));
        }

        @Test
        public void testSmallIntegerJdbcTypes()
        {
            assertEquals(INTEGER, getFromJdbcType(JdbcType.SMALLINT));
            assertEquals(INTEGER, getFromJdbcType(JdbcType.TINYINT));
            assertEquals(INTEGER, getFromJdbcType(JdbcType.INTEGER));
            assertEquals(INTEGER, getFromClass(JdbcType.SMALLINT.getJavaClass()));
            assertEquals(INTEGER, getFromClass(JdbcType.TINYINT.getJavaClass()));
        }
    }
}
