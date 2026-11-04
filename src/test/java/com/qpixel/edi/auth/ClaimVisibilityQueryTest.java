package com.qpixel.edi.auth;

import com.qpixel.edi.entity.*;
import com.qpixel.edi.repository.DocumentRepository;
import java.util.*;
import org.hibernate.boot.MetadataSources;
import org.hibernate.boot.registry.StandardServiceRegistryBuilder;
import org.junit.jupiter.api.Test;
import org.springframework.data.jpa.repository.Query;
import static org.junit.jupiter.api.Assertions.*;

class ClaimVisibilityQueryTest {
    @Test void claimSearchScopesResultsBeforePaginationAndSearch() {
        var registry=new StandardServiceRegistryBuilder().applySetting("hibernate.connection.url","jdbc:h2:mem:"+UUID.randomUUID()+";DB_CLOSE_DELAY=-1")
                .applySetting("hibernate.hbm2ddl.auto","create-drop").applySetting("hibernate.show_sql","false").build();
        try(var factory=new MetadataSources(registry).addAnnotatedClass(Document.class).addAnnotatedClass(DocumentField.class).addAnnotatedClass(DocumentCustody.class).buildMetadata().buildSessionFactory()) {
            try(var session=factory.openSession()) {
                var tx=session.beginTransaction();
                var assigned=new Document(UUID.randomUUID(),DocumentType.MISCELLANEOUS,null,DocumentStatus.COMPLETED);assigned.setDocumentName("Assigned claim");session.persist(assigned);
                var other=new Document(UUID.randomUUID(),DocumentType.MISCELLANEOUS,null,DocumentStatus.COMPLETED);other.setDocumentName("Other claim");session.persist(other);
                var unassigned=new Document(UUID.randomUUID(),DocumentType.MISCELLANEOUS,null,DocumentStatus.COMPLETED);session.persist(unassigned);
                session.flush();
                session.createNativeMutationQuery("INSERT INTO document_custody(document_id,holder) VALUES (:id,'Reviewer@Example.Test')").setParameter("id",assigned.getId()).executeUpdate();
                session.createNativeMutationQuery("INSERT INTO document_custody(document_id,holder) VALUES (:id,'someone@example.test')").setParameter("id",other.getId()).executeUpdate();
                String hql=Arrays.stream(DocumentRepository.class.getMethods()).filter(m->m.getName().equals("searchDocuments")).findFirst().orElseThrow().getAnnotation(Query.class).value();
                var query=session.createQuery(hql,Document.class).setParameter("viewer","reviewer@example.test").setParameter("status",null).setParameter("documentType",null).setParameter("claimId",null).setParameter("q",null).setParameter("field",null).setParameter("archived",false);
                assertEquals(List.of(assigned.getId()),query.getResultList().stream().map(Document::getId).toList());
                assertEquals(3,query.setParameter("viewer",null).getResultList().size());
                assertTrue(query.setParameter("viewer","reviewer@example.test").setParameter("q","%other%").getResultList().isEmpty());
                assertTrue(query.setParameter("archived",true).getResultList().isEmpty());
                tx.rollback();
            }
        } finally { StandardServiceRegistryBuilder.destroy(registry); }
    }
}
