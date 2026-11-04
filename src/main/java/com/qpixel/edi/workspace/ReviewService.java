package com.qpixel.edi.workspace;

import com.qpixel.edi.dto.*;
import com.qpixel.edi.entity.*;
import com.qpixel.edi.repository.DocumentRepository;
import com.qpixel.edi.service.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.http.HttpStatus;
import tools.jackson.databind.ObjectMapper;
import java.nio.file.*;
import java.io.IOException;
import java.time.OffsetDateTime;
import java.util.*;

@Service
public class ReviewService {
    private final JdbcTemplate jdbc;private final DocumentRepository documents;private final StorageService storage;
    private final DocumentFieldIndexingService index;private final ObjectMapper mapper;private final AuditService audit;
    public ReviewService(JdbcTemplate jdbc,DocumentRepository documents,StorageService storage,DocumentFieldIndexingService index,ObjectMapper mapper,AuditService audit) {
        this.jdbc=jdbc;this.documents=documents;this.storage=storage;this.index=index;this.mapper=mapper;this.audit=audit;
    }
    @Transactional
    public Document save(UUID id,long expectedVersion,String decision,String reason,ClaimFormData result) throws IOException {
        return saveInternal(id,expectedVersion,decision,reason,result,false);
    }
    @Transactional
    public Document savePage(UUID id,int page,long expectedVersion,boolean approved,Map<String,Object> correction) throws IOException {
        jdbc.queryForList("SELECT id FROM documents WHERE id=? FOR UPDATE",id);
        var doc=documents.findById(id).orElseThrow(()->new ResponseStatusException(HttpStatus.NOT_FOUND,"Document not found"));
        if(doc.getJsonPath()==null) throw new ResponseStatusException(HttpStatus.CONFLICT,"Extraction unavailable");
        var current=mapper.readValue(Files.readString(Path.of(doc.getJsonPath())),ClaimFormData.class);
        var source=current.getFields().getOrDefault("reviewedLayout",current.getFields().get("layout"));
        if(source==null) throw new ResponseStatusException(HttpStatus.CONFLICT,"Page layout unavailable");
        var layout=mapper.valueToTree(source.getValue());
        var pages=layout.path("pages");
        int position=-1;
        for(int i=0;i<pages.size();i++) if(pages.get(i).path("page").asInt()==page) position=i;
        if(position<0) throw new ResponseStatusException(HttpStatus.BAD_REQUEST,"Document page not found");
        if(correction!=null) {
            var replacement=mapper.valueToTree(correction);
            if(replacement.path("page").asInt()!=page) throw new ResponseStatusException(HttpStatus.BAD_REQUEST,"Page number mismatch");
            ((tools.jackson.databind.node.ArrayNode)pages).set(position,replacement);
        }
        var marks=new LinkedHashMap<String,Object>();
        var existing=current.getFields().get("pageReviews");
        if(existing!=null && existing.getValue() instanceof Map<?,?> map) map.forEach((key,value)->marks.put(key.toString(),value));
        if(approved) marks.put(String.valueOf(page),Map.of("reviewedBy",audit.actor(),"reviewedAt",OffsetDateTime.now().toString()));
        else marks.remove(String.valueOf(page));
        current.getFields().put("pageReviews",field(marks));
        current.getFields().put("reviewedLayout",field(mapper.convertValue(layout,Map.class)));
        var texts=new ArrayList<String>();
        for(var item:pages) {
            var blocks=item.path("blocks");
            if(blocks.isEmpty()) blocks=item.path("lines");
            var text=new ArrayList<String>();
            for(var block:blocks) text.add(block.path("text").asText(""));
            texts.add(String.join("\n\n",text));
        }
        current.getFields().put("reviewedText",field(String.join("\n[PAGE_BREAK]\n",texts)));
        boolean complete=pages.size()>0;
        for(var item:pages) complete &= marks.containsKey(String.valueOf(item.path("page").asInt()));
        return saveInternal(id,expectedVersion,complete ? "VERIFIED" : "DRAFT","Page "+page+(approved ? " reviewed" : " corrections saved"),current,true);
    }
    private static FieldData field(Object value) { var field=new FieldData(); field.setValue(value); field.setConfidence(1); return field; }
    private Document saveInternal(UUID id,long expectedVersion,String decision,String reason,ClaimFormData result,boolean pageReview) throws IOException {
        if(!Set.of("DRAFT","VERIFIED","REJECTED").contains(decision)) throw new ResponseStatusException(HttpStatus.BAD_REQUEST,"Invalid review decision");
        jdbc.queryForList("SELECT id FROM documents WHERE id=? FOR UPDATE",id);
        var doc=documents.findById(id).orElseThrow(()->new ResponseStatusException(HttpStatus.NOT_FOUND,"Document not found"));
        if(doc.isArchived() || "VERIFIED".equals(doc.getReviewState())) throw new ResponseStatusException(HttpStatus.CONFLICT,"Record is archived or already verified");
        if(doc.getReviewVersion()!=expectedVersion) throw new ResponseStatusException(HttpStatus.CONFLICT,"Another reviewer changed this document; reload before saving");
        if(doc.getStatus()!=DocumentStatus.REVIEW_REQUIRED && doc.getStatus()!=DocumentStatus.COMPLETED)
            throw new ResponseStatusException(HttpStatus.CONFLICT,"Processing must finish before review");
        String machinePath=doc.getMachineJsonPath();
        if(machinePath==null) throw new ResponseStatusException(HttpStatus.CONFLICT,"Machine extraction is unavailable");
        String machine=Files.readString(Path.of(machinePath));
        if(result==null) result=mapper.readValue(Files.readString(Path.of(doc.getJsonPath())),ClaimFormData.class);
        if(result.getFields()==null || result.getFields().size()>250) throw new ResponseStatusException(HttpStatus.BAD_REQUEST,"Invalid reviewed fields");
        var original=mapper.readValue(machine,ClaimFormData.class);
        if(!pageReview) {
            var previous=mapper.readValue(Files.readString(Path.of(doc.getJsonPath())),ClaimFormData.class);
            var marks=previous.getFields().get("pageReviews");
            boolean layoutChanged=!Objects.equals(mapper.writeValueAsString(previous.getFields().get("reviewedLayout")),mapper.writeValueAsString(result.getFields().get("reviewedLayout")))
                    || !Objects.equals(mapper.writeValueAsString(previous.getFields().get("reviewedText")),mapper.writeValueAsString(result.getFields().get("reviewedText")));
            result.getFields().remove("pageReviews");
            if(marks!=null && !layoutChanged) result.getFields().put("pageReviews",marks);
        }
        if("VERIFIED".equals(decision) && original.getFields().containsKey("layout")) {
            var pages=mapper.valueToTree(original.getFields().get("layout").getValue()).path("pages");
            var reviews=result.getFields().get("pageReviews");
            var marks=reviews==null ? Map.of() : reviews.getValue();
            for(var page:pages) if(!(marks instanceof Map<?,?> map) || !map.containsKey(String.valueOf(page.path("page").asInt())))
                throw new ResponseStatusException(HttpStatus.CONFLICT,"Review every page in Layout before approving the document");
        }

        // Evidence and verbatim OCR remain machine-owned. Corrections belong to reviewed fields.
        for(String key:List.of("rawText","layout","layoutText")) {
            if(original.getFields().containsKey(key)) result.getFields().put(key,original.getFields().get(key));
        }
        for(var entry:result.getFields().entrySet()) {
            if(entry.getKey().length()>300 || entry.getValue()==null) throw new ResponseStatusException(HttpStatus.BAD_REQUEST,"Invalid field");
        }
        if("VERIFIED".equals(decision)) for(var entry:result.getFields().entrySet())
            if(!Set.of("rawText","layout","layoutText").contains(entry.getKey())) entry.getValue().setNeedsReview(false);
        result.setDocumentId(id.toString());result.setDocumentType(doc.getDocumentType().toValue());
        result.setStatus("VERIFIED".equals(decision) ? "COMPLETED" : "REVIEW_REQUIRED");result.setProcessedAt(OffsetDateTime.now());
        validateDepth(result.getFields(),0);
        String json=mapper.writeValueAsString(result);
        if(json.length()>20_000_000) throw new ResponseStatusException(HttpStatus.PAYLOAD_TOO_LARGE,"Review payload exceeds limit");
        if(reason!=null && reason.length()>2000) throw new ResponseStatusException(HttpStatus.BAD_REQUEST,"Review reason is too long");
        if("REJECTED".equals(decision) && (reason==null || reason.isBlank())) throw new ResponseStatusException(HttpStatus.BAD_REQUEST,"Explain why this document was rejected");
        long next=expectedVersion+1;
        String hash=FileInspection.sha256(json);
        jdbc.update("INSERT INTO review_versions(id,document_id,version,decision,actor,reason,machine_json,reviewed_json,sha256) VALUES (?,?,?,?,?,?,?,?,?)",
            UUID.randomUUID(),id,next,decision,audit.actor(),reason,machine,json,hash);
        Path path=storage.saveCompletedJson(id,json);
        doc.setCompletedPath(path.toString());doc.setJsonPath(path.toString());doc.setReviewVersion(next);doc.setReviewState(decision);
        doc.setStatus(DocumentStatus.fromValue(result.getStatus()));documents.saveAndFlush(doc);index.indexDocument(id,result);
        audit.record("REVIEW_"+decision,id,Map.of("version",next,"sha256",hash));return doc;
    }
    private void validateDepth(Object value,int depth) {
        if(depth>24) throw new ResponseStatusException(HttpStatus.BAD_REQUEST,"Reviewed field nesting exceeds limit");
        if(value instanceof Map<?,?> map) for(var item:map.values()) validateDepth(item,depth+1);
        else if(value instanceof java.util.List<?> list) for(var item:list) validateDepth(item,depth+1);
        else if(value instanceof FieldData field) validateDepth(field.getValue(),depth+1);
    }

}
