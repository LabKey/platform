/*
 * Copyright (c) 2017-2026 LabKey Corporation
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
package org.labkey.experiment.api;

import org.jetbrains.annotations.NotNull;
import org.junit.Test;
import org.labkey.api.attachments.AttachmentParentType;
import org.labkey.api.data.Container;
import org.labkey.api.data.DbSchema;
import org.labkey.api.data.SQLFragment;
import org.labkey.api.data.SqlSelector;
import org.labkey.api.data.TableInfo;
import org.labkey.api.data.dialect.SqlDialect;
import org.labkey.api.exp.Lsid;
import org.labkey.api.exp.OntologyManager;
import org.labkey.api.exp.PropertyType;
import org.labkey.api.exp.api.ExpDataClass;
import org.labkey.api.exp.api.ExperimentService;
import org.labkey.api.exp.property.ConceptURIVocabularyDomainProvider;
import org.labkey.api.exp.property.Domain;
import org.labkey.api.exp.property.PropertyService;
import org.labkey.api.exp.query.DataClassUserSchema;
import org.labkey.api.gwt.client.model.GWTPropertyDescriptor;
import org.labkey.api.security.permissions.AbstractContainerScopingTest;
import org.labkey.api.util.Pair;

import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.TreeSet;

public class ExpDataClassType implements AttachmentParentType
{
    private static final AttachmentParentType INSTANCE = new ExpDataClassType();

    private ExpDataClassType()
    {
    }

    public static AttachmentParentType get()
    {
        return INSTANCE;
    }

    @Override
    public @NotNull String getUniqueName()
    {
        return "DataClass";
    }

    @Override
    public @NotNull SQLFragment getSelectEntityIdContainerAndDescriptionSql()
    {
        Set<Long> classIds = getClassIdsWithAttachmentFields();
        if (classIds.isEmpty())
            return NO_ROWS;

        TableInfo dataClassTable = ExperimentService.get().getTinfoDataClass();
        SqlDialect dialect = dataClassTable.getSqlDialect();

        // ExpDataClass attachments use the LSID's ObjectId as the attachment parent EntityId
        Pair<SQLFragment, SQLFragment> objectId = Lsid.getSqlExpressionToExtractObjectId(SQLFragment.unsafe("d.LSID"));

        return SQLFragment.unsafe("SELECT ")
            .append(objectId.first)
            .unsafeAppend(" AS EntityId, d.Container, ")
            .append(dialect.concatenate(SQLFragment.unsafe("dc.Name"), SQLFragment.unsafe("':'"), SQLFragment.unsafe("d.Name")))
            .unsafeAppend(" AS Description FROM ")
            .append(ExperimentService.get().getTinfoData(), "d")
            .unsafeAppend(" INNER JOIN ")
            .append(dataClassTable, "dc")
            .unsafeAppend(" ON dc.RowId = d.ClassId WHERE ")
            .appendInClause(SQLFragment.unsafe("d.ClassId"), classIds, dialect)
            .unsafeAppend(" AND ")
            .append(objectId.second);
    }

    private record PropertyRow(long rowId, String lsid, String name, String rangeURI, String conceptURI)
    {
        boolean isAttachment()
        {
            return PropertyType.getFromURI(conceptURI, rangeURI) == PropertyType.ATTACHMENT;
        }
    }

    /**
     * RowIds of the data classes with an attachment field, either their own or one supplied by a vocabulary domain (e.g.,
     * Structure2D on SMILES fields). Building every data class TableInfo to inspect its columns takes seconds on servers
     * with many data classes.
     */
    private static Set<Long> getClassIdsWithAttachmentFields()
    {
        DbSchema schema = ExperimentService.get().getSchema();
        SQLFragment sql = SQLFragment.unsafe("SELECT dc.RowId, dc.LSID, pd.Name, pd.RangeURI, pd.ConceptURI FROM ")
            .append(ExperimentService.get().getTinfoDataClass(), "dc")
            .unsafeAppend(" INNER JOIN ").append(OntologyManager.getTinfoDomainDescriptor(), "dd").unsafeAppend(" ON dd.DomainURI = dc.LSID")
            .unsafeAppend(" INNER JOIN ").append(OntologyManager.getTinfoPropertyDomain(), "pdm").unsafeAppend(" ON pdm.DomainId = dd.DomainId")
            .unsafeAppend(" INNER JOIN ").append(OntologyManager.getTinfoPropertyDescriptor(), "pd").unsafeAppend(" ON pd.PropertyId = pdm.PropertyId")
            .unsafeAppend(" WHERE ").appendInClause(SQLFragment.unsafe("pd.RangeURI"), PropertyType.ATTACHMENT.getRecognizedURIs(), schema.getSqlDialect())
            .unsafeAppend(" OR pd.ConceptURI IS NOT NULL");

        Set<Long> classIds = new TreeSet<>();
        new SqlSelector(schema, sql).stream(PropertyRow.class)
            .filter(row -> row.isAttachment() || hasVocabularyAttachment(row))
            .forEach(row -> classIds.add(row.rowId()));

        return classIds;
    }

    private static boolean hasVocabularyAttachment(PropertyRow row)
    {
        ConceptURIVocabularyDomainProvider provider = row.conceptURI() == null ? null : PropertyService.get().getConceptUriVocabularyDomainProvider(row.conceptURI());
        if (provider == null)
            return false;

        ExpDataClass dataClass = ExperimentService.get().getDataClass(row.lsid());
        String domainURI = dataClass == null ? null : provider.getDomainURI(row.name(), dataClass);
        Domain domain = domainURI == null ? null : PropertyService.get().getDomain(dataClass.getContainer(), domainURI);

        return domain != null && domain.getProperties().stream().anyMatch(dp -> dp.getPropertyType() == PropertyType.ATTACHMENT);
    }

    public static class TestCase extends AbstractContainerScopingTest
    {
        // Biologics registers a vocabulary provider for this concept that supplies an attachment field
        private static final String SMILES_CONCEPT_URI = "http://www.labkey.org/exp/xml#smiles";

        @Test
        public void testClassIdsWithAttachmentFields() throws Exception
        {
            Container c = createContainer("A");
            GWTPropertyDescriptor smiles = new GWTPropertyDescriptor("Smiles", PropertyType.STRING.getTypeUri());
            smiles.setConceptURI(SMILES_CONCEPT_URI);
            ExpDataClass withAttachment = createDataClass(c, "WithAttachment", new GWTPropertyDescriptor("File", PropertyType.ATTACHMENT.getTypeUri()));
            ExpDataClass withShortUri = createDataClass(c, "WithShortUri", new GWTPropertyDescriptor("File", "attachment"));
            ExpDataClass plain = createDataClass(c, "Plain", new GWTPropertyDescriptor("Notes", PropertyType.STRING.getTypeUri()));
            ExpDataClass withSmiles = createDataClass(c, "WithSmiles", smiles);

            Set<Long> classIds = getClassIdsWithAttachmentFields();
            assertTrue(classIds.contains(withAttachment.getRowId()));
            assertTrue(classIds.contains(withShortUri.getRowId()));
            assertFalse(classIds.contains(plain.getRowId()));

            DataClassUserSchema schema = new DataClassUserSchema(c, getAdmin());
            for (ExpDataClass dataClass : List.of(withAttachment, withShortUri, plain, withSmiles))
            {
                boolean expected = Objects.requireNonNull(schema.getTable(dataClass.getName())).getColumns().stream()
                    .anyMatch(col -> col.getPropertyType() == PropertyType.ATTACHMENT);
                assertEquals(dataClass.getName(), expected, classIds.contains(dataClass.getRowId()));
            }
        }

        private ExpDataClass createDataClass(Container c, String name, GWTPropertyDescriptor property) throws Exception
        {
            return ExperimentService.get().createDataClass(c, getAdmin(), name, null, List.of(property), List.of(), null, null);
        }
    }
}
