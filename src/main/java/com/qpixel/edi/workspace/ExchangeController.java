package com.qpixel.edi.workspace;

import com.qpixel.edi.repository.DocumentRepository;
import com.qpixel.edi.dto.ClaimFormData;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.web.bind.annotation.*;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.http.*;
import org.springframework.web.server.ResponseStatusException;
import tools.jackson.databind.ObjectMapper;
import java.nio.file.*;
import java.io.*;
import java.util.*;
import javax.xml.stream.*;

/** Canonical exports, explicitly not partner-certified EDI transactions. */
@RestController @RequestMapping("/api/v1/documents/{id}/exchange")
public class ExchangeController {
    private final DocumentRepository documents;private final JdbcTemplate jdbc;private final ObjectMapper mapper;private final AuditService audit;
    public ExchangeController(DocumentRepository documents,JdbcTemplate jdbc,ObjectMapper mapper,AuditService audit){this.documents=documents;this.jdbc=jdbc;this.mapper=mapper;this.audit=audit;}
    @GetMapping public List<Map<String,Object>> history(@PathVariable UUID id) {
        return jdbc.queryForList("SELECT * FROM exchange_records WHERE document_id=? ORDER BY created_at DESC LIMIT 200",id);
    }
    @PostMapping @Transactional
    public ResponseEntity<String> export(@PathVariable UUID id,@RequestParam(defaultValue="json") String format,@RequestParam String partner) throws IOException,XMLStreamException {
        if(!Set.of("json","xml").contains(format) || partner.isBlank() || partner.length()>250) throw new ResponseStatusException(HttpStatus.BAD_REQUEST,"Invalid export format or recipient");
        var doc=documents.findById(id).orElseThrow(()->new ResponseStatusException(HttpStatus.NOT_FOUND,"Document not found"));
        if(!"VERIFIED".equals(doc.getReviewState()) || doc.isArchived()) throw new ResponseStatusException(HttpStatus.CONFLICT,"Only verified active records can be exported");
        var data=mapper.readValue(Files.readString(Path.of(doc.getJsonPath())),ClaimFormData.class);
        Map<String,Object> fields=new TreeMap<>();data.getFields().forEach((key,value)->{
            if(!Set.of("layout","rawText","layoutText").contains(key)) fields.put(key,value.getValue());
        });
        Map<String,Object> record=new LinkedHashMap<>();record.put("schema","claims-document/v1");record.put("documentId",id);record.put("claimId",doc.getClaimId());
        record.put("reviewVersion",doc.getReviewVersion());record.put("originalSha256",doc.getOriginalSha256());record.put("documentType",doc.getDocumentType());record.put("fields",fields);
        String payload=mapper.writeValueAsString(record);
        if(format.equals("xml")) {
            var out=new StringWriter();var writer=XMLOutputFactory.newFactory().createXMLStreamWriter(out);
            writer.writeStartDocument("UTF-8","1.0");writer.writeStartElement("claimDocument");writer.writeAttribute("schema","claims-document/v1");
            for(var entry:record.entrySet()) {
                writer.writeStartElement(entry.getKey());writer.writeCharacters(entry.getValue() instanceof Map ? mapper.writeValueAsString(entry.getValue()) : Objects.toString(entry.getValue(),""));writer.writeEndElement();
            }
            writer.writeEndElement();writer.writeEndDocument();writer.close();payload=out.toString();
        }
        UUID transaction=UUID.randomUUID();String hash=FileInspection.sha256(payload);
        jdbc.update("INSERT INTO exchange_records(id,document_id,review_version,format,partner,actor,payload_sha256) VALUES (?,?,?,?,?,?,?)",transaction,id,doc.getReviewVersion(),format,partner,audit.actor(),hash);
        audit.record("CANONICAL_EXPORT",id,Map.of("transactionId",transaction,"partner",partner,"format",format,"sha256",hash));
        return ResponseEntity.ok().header("Content-Disposition","attachment; filename=\""+id+"-v"+doc.getReviewVersion()+"."+format+"\"")
            .header("X-Exchange-Id",transaction.toString()).contentType(format.equals("xml") ? MediaType.APPLICATION_XML : MediaType.APPLICATION_JSON).body(payload);
    }
}
